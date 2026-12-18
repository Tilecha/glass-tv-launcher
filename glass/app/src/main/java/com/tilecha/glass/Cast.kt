package com.tilecha.glass

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpParameters
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.ScreenCapturerAndroid
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SoftwareVideoDecoderFactory
import org.webrtc.SoftwareVideoEncoderFactory
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The TV screen on the phone, live, with touch control back.
 *
 * WebRTC: the phone (mini app) sends an offer through the encrypted relay, the TV answers; video then goes directly
 * between the two (peer to peer on the same Wi-Fi, through STUN over the internet). This TV has no hardware video
 * encoder, so the picture is VP8 in software; WebRTC lowers resolution or frame rate by itself when the CPU or the
 * network cannot keep up, and the phone plays with no extra buffering.
 * The data channel "ctl" carries taps, swipes, keys and text from the phone.
 */
object Cast {
    private val ui = Handler(Looper.getMainLooper())
    @Volatile var active = false; private set
    private var pendingOffer: String? = null
    private var pendingDone: ((String?) -> Unit)? = null
    private var projData: Intent? = null

    private var factory: PeerConnectionFactory? = null
    private var egl: EglBase? = null
    private var capturer: ScreenCapturerAndroid? = null
    private var helper: SurfaceTextureHelper? = null
    @Volatile private var lastFrame = 0L
    private var source: VideoSource? = null
    private var track: VideoTrack? = null
    private var pc: PeerConnection? = null
    private var dc: DataChannel? = null
    private var app: Context? = null

    /** Called from the relay thread with the phone's offer; [done] gets the answer SDP or null. */
    fun start(ctx: Context, offer: String, done: (String?) -> Unit) {
        app = ctx.applicationContext
        stop()
        pendingOffer = offer; pendingDone = done
        val data = projData
        if (data != null) { connect(); return }
        // screen capture needs the user's consent once per run: skipped when the TV's own adb allows it (appop)
        thread {
            Shell.run(ctx, "appops set ${ctx.packageName} PROJECT_MEDIA allow")
            ui.post { ctx.startActivity(Intent(ctx, CastActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    internal fun granted(data: Intent?) {
        val c = app ?: return
        if (data == null) { finish(null); return }
        projData = data
        // Android needs a foreground service of type mediaProjection running before the capture starts
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(Intent(c, CastService::class.java)) else c.startService(Intent(c, CastService::class.java))
        ui.postDelayed({ thread { connect() } }, 300)
    }

    private fun finish(answer: String?) { val d = pendingDone; pendingDone = null; pendingOffer = null; d?.invoke(answer) }

    private fun connect() {
        val c = app ?: return finish(null)
        val offer = pendingOffer ?: return
        try {
            if (factory == null) {
                PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(c).createInitializationOptions())
                egl = EglBase.create()
                factory = PeerConnectionFactory.builder()
                    .setVideoEncoderFactory(SoftwareVideoEncoderFactory())
                    .setVideoDecoderFactory(SoftwareVideoDecoderFactory())
                    .createPeerConnectionFactory()
            }
            val f = factory!!
            val dm = c.resources.displayMetrics
            val w = maxOf(dm.widthPixels, dm.heightPixels).coerceAtMost(1280); val h = (w * minOf(dm.widthPixels, dm.heightPixels) / maxOf(dm.widthPixels, dm.heightPixels)) and 1.inv()
            val cap = ScreenCapturerAndroid(projData, object : MediaProjection.Callback() { override fun onStop() { stop() } })
            helper = SurfaceTextureHelper.create("glass-cast", egl!!.eglBaseContext)
            source = f.createVideoSource(false)
            source!!.adaptOutputFormat(w, h, 30)   // the display refresh can give more than 30 frames a second: no use, only load
            // the virtual display gives a frame only when the screen changes: the first one comes before the phone is
            // connected and a still screen would then stay black there. When nothing came for a while, the display is
            // made again, which yields a fresh frame.
            val obs = source!!.capturerObserver
            cap.initialize(helper, c, object : org.webrtc.CapturerObserver {
                override fun onCapturerStarted(ok: Boolean) = obs.onCapturerStarted(ok)
                override fun onCapturerStopped() = obs.onCapturerStopped()
                override fun onFrameCaptured(fr: org.webrtc.VideoFrame) { lastFrame = System.currentTimeMillis(); obs.onFrameCaptured(fr) }
            })
            cap.startCapture(w, h, 30)
            capturer = cap
            thread(name = "cast-refresh") {
                while (capturer === cap) {
                    try { Thread.sleep(80) } catch (e: InterruptedException) { }
                    if (capturer !== cap) break
                    if (System.currentTimeMillis() - lastFrame > 200) try { cap.changeCaptureFormat(w, h, 30); lastFrame = System.currentTimeMillis() } catch (e: Throwable) { }
                }
            }
            track = f.createVideoTrack("screen", source)

            val gathered = CountDownLatch(1)
            val cfg = PeerConnection.RTCConfiguration(listOf(PeerConnection.IceServer.builder(listOf("stun:stun.l.google.com:19302", "stun:stun.cloudflare.com:3478")).createIceServer()))
            cfg.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            val p = f.createPeerConnection(cfg, object : PeerConnection.Observer {
                override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) { if (s == PeerConnection.IceGatheringState.COMPLETE) gathered.countDown() }
                override fun onConnectionChange(s: PeerConnection.PeerConnectionState) {
                    android.util.Log.i("Glass", "cast: $s")
                    when (s) {
                        PeerConnection.PeerConnectionState.CONNECTED -> { active = true; GlassAccess.inst?.bubble(AiSession.L("Экран транслируется на телефон", "Екран транслюється на телефон"), 3500) }
                        PeerConnection.PeerConnectionState.FAILED -> thread { stop() }
                        PeerConnection.PeerConnectionState.DISCONNECTED -> ui.postDelayed({ if (pc?.connectionState() == PeerConnection.PeerConnectionState.DISCONNECTED) thread { stop() } }, 6000)
                        else -> Unit
                    }
                }
                override fun onDataChannel(d: DataChannel) { dc = d; d.registerObserver(object : DataChannel.Observer {
                    override fun onBufferedAmountChange(p0: Long) {}
                    override fun onStateChange() {}
                    override fun onMessage(b: DataChannel.Buffer) {
                        val bytes = ByteArray(b.data.remaining()).also { b.data.get(it) }
                        try { control(c, JSONObject(String(bytes))) } catch (e: Exception) { }
                    }
                }) }
                override fun onSignalingChange(s: PeerConnection.SignalingState) {}
                override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) {}
                override fun onIceConnectionReceivingChange(b: Boolean) {}
                override fun onIceCandidate(i: IceCandidate) {}
                override fun onIceCandidatesRemoved(i: Array<out IceCandidate>) {}
                override fun onAddStream(m: MediaStream) {}
                override fun onRemoveStream(m: MediaStream) {}
                override fun onRenegotiationNeeded() {}
                override fun onAddTrack(r: RtpReceiver, m: Array<out MediaStream>) {}
            }) ?: return finish(null)
            pc = p

            val err = arrayOfNulls<String>(1)
            fun sync(block: (SdpObserver) -> Unit) {
                val l = CountDownLatch(1)
                block(object : SdpObserver {
                    override fun onCreateSuccess(d: SessionDescription) { p.setLocalDescription(object : SdpObserver {
                        override fun onCreateSuccess(x: SessionDescription) {}
                        override fun onSetSuccess() { l.countDown() }
                        override fun onCreateFailure(e: String) { err[0] = e; l.countDown() }
                        override fun onSetFailure(e: String) { err[0] = e; l.countDown() } }, d) }
                    override fun onSetSuccess() { l.countDown() }
                    override fun onCreateFailure(e: String) { err[0] = e; l.countDown() }
                    override fun onSetFailure(e: String) { err[0] = e; l.countDown() }
                })
                l.await(10, TimeUnit.SECONDS)
            }
            sync { o -> p.setRemoteDescription(o, SessionDescription(SessionDescription.Type.OFFER, offer)) }
            if (err[0] != null) { android.util.Log.w("Glass", "cast offer: ${err[0]}"); stop(); return finish(null) }
            // the phone offered to receive video: send the screen on that transceiver
            val tr = p.transceivers.firstOrNull { it.mediaType == MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO }
            if (tr != null) { tr.sender.setTrack(track, false); tr.direction = RtpTransceiver.RtpTransceiverDirection.SEND_ONLY }
            else p.addTrack(track, listOf("glass"))
            p.senders.firstOrNull { it.track()?.kind() == "video" }?.let { s ->
                val ps = s.parameters
                ps.degradationPreference = RtpParameters.DegradationPreference.BALANCED
                ps.encodings.forEach { e -> e.maxBitrateBps = 8_000_000; e.minBitrateBps = 300_000; e.maxFramerate = 30 }
                s.parameters = ps
            }
            sync { o -> p.createAnswer(o, MediaConstraints()) }
            if (err[0] != null) { android.util.Log.w("Glass", "cast answer: ${err[0]}"); stop(); return finish(null) }
            gathered.await(4, TimeUnit.SECONDS)
            finish(p.localDescription?.description)
        } catch (e: Throwable) {
            android.util.Log.w("Glass", "cast", e); stop(); finish(null)
        }
    }

    /** Touch and keys from the phone. Coordinates come as fractions of the picture. */
    private fun control(c: Context, m: JSONObject) {
        val acc = GlassAccess.inst
        val dm = c.resources.displayMetrics
        fun px(f: Double, size: Int) = (f.coerceIn(0.0, 1.0) * size).toFloat()
        when (m.optString("t")) {
            "tap" -> acc?.gesture(px(m.optDouble("x"), dm.widthPixels), px(m.optDouble("y"), dm.heightPixels), null, null, if (m.optBoolean("long")) 700 else 60)
            "swipe" -> acc?.gesture(px(m.optDouble("x1"), dm.widthPixels), px(m.optDouble("y1"), dm.heightPixels), px(m.optDouble("x2"), dm.widthPixels), px(m.optDouble("y2"), dm.heightPixels), m.optLong("ms", 250).coerceIn(50, 2000))
            "key" -> thread { AgentTools(c) { true }.call("key", JSONObject().put("name", m.optString("name")).put("quick", true)) }
            "text" -> thread { acc?.type(m.optString("text").take(300), m.optBoolean("submit")) }
            "stop" -> thread { stop() }
        }
    }

    // one stop at a time: the connection callbacks, the phone and the projection can all ask for it at once
    // (a second dispose of the same peer connection crashes inside the native library)
    @Synchronized fun stop() {
        val was = active || pc != null || capturer != null
        if (!was) return
        active = false
        val p = pc; pc = null; val d = dc; dc = null
        try { d?.unregisterObserver(); d?.close(); d?.dispose() } catch (e: Throwable) { }
        try { p?.close() } catch (e: Throwable) { }; try { p?.dispose() } catch (e: Throwable) { }
        try { capturer?.stopCapture() } catch (e: Throwable) { }; try { capturer?.dispose() } catch (e: Throwable) { }; capturer = null
        try { track?.dispose() } catch (e: Throwable) { }; track = null
        try { source?.dispose() } catch (e: Throwable) { }; source = null
        try { helper?.dispose() } catch (e: Throwable) { }; helper = null
        // a projection token is single use: the next cast asks again (silently when the appop allows it)
        projData = null
        app?.let { it.stopService(Intent(it, CastService::class.java)) }
        if (was) GlassAccess.inst?.bubble(AiSession.L("Трансляция на телефон остановлена", "Трансляцію на телефон зупинено"), 2500)
    }
}

/** Asks for screen capture (the system consent; with the appop set it answers by itself). Non-exported. */
class CastActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(mpm.createScreenCaptureIntent(), 5)
        // nobody at the TV: press the consent button ourselves (the phone user asked for it)
        Handler(Looper.getMainLooper()).postDelayed({ GlassAccess.inst?.clickSystem(listOf("Начать", "Почати", "Розпочати", "Start now", "Start")) }, 900)
    }
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        Cast.granted(if (res == RESULT_OK) data else null)
        finish()
    }
}

class CastService : Service() {
    override fun onBind(i: Intent?): IBinder? = null
    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val n = (if (Build.VERSION.SDK_INT >= 26) { nm.createNotificationChannel(NotificationChannel("cast", "Cast", NotificationManager.IMPORTANCE_LOW)); Notification.Builder(this, "cast") } else @Suppress("DEPRECATION") Notification.Builder(this)).setContentTitle("Glass").setContentText(AiSession.L("Экран транслируется на телефон", "Екран транслюється на телефон")).setSmallIcon(R.drawable.ic_tv).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(7, n)
        return START_NOT_STICKY
    }
}

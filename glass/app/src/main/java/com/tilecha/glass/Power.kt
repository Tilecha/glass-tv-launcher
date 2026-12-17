package com.tilecha.glass

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager

/**
 * "Turn the TV off/on" from the phone. Real standby (the power key) cuts the network, so nothing could wake the TV again;
 * "off" is therefore a soft off: the backlight goes out (root on CVTE userdebug), a black overlay covers the screen
 * (works everywhere), playback pauses and the sound is muted. The TV stays online: "on" from the phone, or any remote key,
 * brings it back. [standby] is the real one, for the night.
 */
object Power {
    @Volatile var softOff = false; private set
    private val ui = Handler(Looper.getMainLooper())
    private var black: View? = null
    private const val BL = "/sys/class/backlight/backlight"
    private var mutedByUs = false
    private val sleepWatch = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: android.content.Intent) { kotlin.concurrent.thread { on(c) } }
    }

    /**
     * TV boxes: the remote's power key puts the box to sleep and the USB port of an air mouse dongle goes dead with it,
     * so the air mouse cannot wake it. While the screen is off we hold the CPU awake (partial wake lock): the port stays
     * powered and any air mouse key turns the screen back on. Not on CVTE TVs (their standby is the TV's own power state).
     */
    @Volatile private var wake: android.os.PowerManager.WakeLock? = null
    private var awakeWatching = false
    @Volatile private var hdmiOffAt = 0L
    @Synchronized fun keepUsbAwake(ctx: Context) {
        val app = ctx.applicationContext
        if (awakeWatching) return
        if (try { app.packageManager.getPackageInfo("com.cvte.tv.launcher.space", 0); true } catch (e: Exception) { false }) return
        if (!app.getSharedPreferences("glass", Context.MODE_PRIVATE).getBoolean("wake_by_remote", true)) return
        awakeWatching = true
        val f = android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF).apply { addAction(android.content.Intent.ACTION_SCREEN_ON); addAction("android.intent.action.HDMI_PLUGGED") }
        app.registerReceiver(object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: android.content.Intent) {
                if (i.action == "android.intent.action.HDMI_PLUGGED") { if (!i.getBooleanExtra("state", true)) hdmiOffAt = System.currentTimeMillis(); return }
                if (i.action == android.content.Intent.ACTION_SCREEN_OFF && !softOff && System.currentTimeMillis() - hdmiOffAt > 10_000
                    && app.getSharedPreferences("glass", Context.MODE_PRIVATE).getBoolean("box_nosleep", false)) {
                    // the box is not to be switched off from the air mouse (it could not be woken again): the user switches the TV off.
                    // Screen back on at once. Not when the TV itself went away (HDMI unplugged / TV off), so the TV is not turned back on.
                    android.util.Log.i("Glass", "box went to sleep: waking it again (the TV is what gets switched off)")
                    @Suppress("DEPRECATION") (app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
                        .newWakeLock(android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP or android.os.PowerManager.ON_AFTER_RELEASE, "glass:nosleep")
                        .acquire(1500)
                }
                if (i.action == android.content.Intent.ACTION_SCREEN_OFF) {
                    if (wake?.isHeld != true) wake = (app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
                        .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "glass:remote").apply { setReferenceCounted(false); acquire(12 * 3600_000L) }
                    android.util.Log.i("Glass", "screen off: holding the box awake for the air mouse")
                } else { try { wake?.release() } catch (e: Exception) { }; wake = null }
            }
        }, f)
    }

    fun off(ctx: Context): String {
        if (softOff) return "already off"
        softOff = true
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE)); am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
        if (!am.isStreamMute(AudioManager.STREAM_MUSIC)) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0); mutedByUs = true }
        overlay(true)
        // the remote's power key during a soft off: restore everything before the real standby, or the TV would wake up dark
        val app = ctx.applicationContext
        ui.post { try { app.registerReceiver(sleepWatch, android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_OFF)) } catch (e: Exception) { } }
        val bl = backlight(ctx, false)
        return if (bl) "screen off (backlight off)" else "screen off (black screen)"
    }

    fun on(ctx: Context): String {
        if (!softOff) return "already on"
        softOff = false
        val app = ctx.applicationContext
        ui.post { try { app.unregisterReceiver(sleepWatch) } catch (e: Exception) { } }
        backlight(ctx, true)
        overlay(false)
        if (mutedByUs) { (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0); mutedByUs = false }
        return "screen on"
    }

    /** Real standby: after it the TV is offline until the remote's power key. */
    fun standby(ctx: Context): String {
        if (softOff) on(ctx)
        val ok = (android.os.Build.VERSION.SDK_INT >= 28 && GlassAccess.inst?.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) == true) || Shell.key(ctx, KeyEvent.KEYCODE_SLEEP)
        return if (ok) "standby" else "not available"
    }

    private fun backlight(ctx: Context, on: Boolean): Boolean {
        // the app itself may not even look into /sys/class/backlight (SELinux): the shell checks it
        if (Shell.run(ctx, "id")?.contains("uid=0") != true && !Shell.root(ctx)) return false
        val v = if (on) "\$(cat $BL/max_brightness)" else "0"
        return Shell.run(ctx, "echo $v > $BL/brightness; cat $BL/brightness")?.trim()?.let { if (on) it != "0" else it == "0" } == true
    }

    private fun overlay(show: Boolean) {
        ui.post {
            val acc = GlassAccess.inst ?: return@post
            val wm = acc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            if (show && black == null) {
                val v = View(acc).apply { setBackgroundColor(Color.BLACK) }
                val lp = WindowManager.LayoutParams(-1, -1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.OPAQUE)
                try { wm.addView(v, lp); black = v } catch (e: Exception) { }
            } else if (!show) black?.let { try { wm.removeView(it) } catch (e: Exception) { }; black = null }
        }
    }
}

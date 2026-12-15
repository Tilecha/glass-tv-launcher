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

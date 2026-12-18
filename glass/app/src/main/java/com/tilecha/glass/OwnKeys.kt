package com.tilecha.glass

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.inputmethod.BaseInputConnection
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Remote keys from the phone for Glass's own screens on boxes without adb: real key events into our window. */
object OwnKeys {
    @Volatile private var top: Activity? = null
    fun watch(app: Application) = app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(a: Activity) { top = a }
        override fun onActivityPaused(a: Activity) { if (top === a) top = null }
        override fun onActivityCreated(a: Activity, b: Bundle?) { }
        override fun onActivityStarted(a: Activity) { }
        override fun onActivityStopped(a: Activity) { }
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) { }
        override fun onActivityDestroyed(a: Activity) { }
    })
    val front get() = top != null
    /** null: no screen of ours in front. */
    fun press(code: Int): Boolean? {
        val a = top ?: return null
        val done = CountDownLatch(1); var ok = false
        Handler(Looper.getMainLooper()).post {
            try {
                val c = BaseInputConnection(a.window.decorView, false); val t = SystemClock.uptimeMillis()
                // the window may still be in touch mode after a tap: then arrows only leave it, like on a real remote
                ok = c.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0)) or c.sendKeyEvent(KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
                ok = true
            } catch (e: Exception) { android.util.Log.i("Glass", "own key: $e") }
            done.countDown()
        }
        done.await(2, TimeUnit.SECONDS)
        return if (ok) true else null
    }
}

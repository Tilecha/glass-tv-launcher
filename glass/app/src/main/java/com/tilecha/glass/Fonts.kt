package com.tilecha.glass

import android.app.Application
import android.content.Context
import android.graphics.Typeface

/** Manrope (SIL OFL) everywhere: explicit uses go through Fonts.*, plain TextViews get it as the process default. */
object Fonts {
    var light: Typeface = Typeface.DEFAULT; private set
    var regular: Typeface = Typeface.DEFAULT; private set
    var medium: Typeface = Typeface.DEFAULT; private set
    var bold: Typeface = Typeface.DEFAULT_BOLD; private set
    private var done = false

    fun of(bold: Boolean) = if (bold) this.bold else regular

    @Synchronized fun install(ctx: Context) {
        if (done) return
        done = true
        try {
            val a = ctx.assets
            light = Typeface.createFromAsset(a, "fonts/Manrope-300.ttf")
            regular = Typeface.createFromAsset(a, "fonts/Manrope-400.ttf")
            medium = Typeface.createFromAsset(a, "fonts/Manrope-500.ttf")
            bold = Typeface.createFromAsset(a, "fonts/Manrope-600.ttf")
        } catch (e: Exception) { android.util.Log.w("Glass", "fonts: $e"); return }
        // default typeface of this process (TextViews without an explicit font); hidden API, allowed by hidden_api_policy
        try {
            Typeface::class.java.getDeclaredMethod("setDefault", Typeface::class.java).apply { isAccessible = true }.invoke(null, regular)
        } catch (e: Throwable) { android.util.Log.w("Glass", "font default: $e") }
        fun put(name: String, v: Typeface) = try {
            Typeface::class.java.getDeclaredField(name).apply { isAccessible = true }.set(null, v)
        } catch (e: Throwable) { android.util.Log.w("Glass", "font $name: $e") }
        put("DEFAULT", regular); put("SANS_SERIF", regular); put("DEFAULT_BOLD", bold)
        try {
            val f = Typeface::class.java.getDeclaredField("sDefaults").apply { isAccessible = true }
            f.set(null, arrayOf(regular, bold, regular, bold))
        } catch (e: Throwable) { android.util.Log.w("Glass", "font defaults: $e") }
        try {
            @Suppress("UNCHECKED_CAST")
            val map = Typeface::class.java.getDeclaredField("sSystemFontMap").apply { isAccessible = true }.get(null) as MutableMap<String, Typeface>
            val m = HashMap(map)
            m["sans-serif"] = regular; m["sans-serif-light"] = light; m["sans-serif-medium"] = medium
            Typeface::class.java.getDeclaredField("sSystemFontMap").set(null, m)
        } catch (e: Throwable) { android.util.Log.w("Glass", "font map: $e") }
    }
}

fun crashDir(c: android.content.Context): java.io.File = c.createDeviceProtectedStorageContext().filesDir

class GlassApp : Application() {
    companion object { @Volatile var app: Application? = null }
    override fun onCreate() {
        super.onCreate()
        app = this
        OwnKeys.watch(this)
        // every crash goes to a file (device storage: readable before unlock too); remote help "log" returns it
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val f = java.io.File(crashDir(this), "crash.txt")
                if (f.length() > 60_000) f.writeText(f.readText().takeLast(30_000))
                f.appendText("=== " + java.util.Date() + " thread " + t.name + " v" + packageManager.getPackageInfo(packageName, 0).versionName + "\n" + android.util.Log.getStackTraceString(e) + "\n")
            } catch (x: Throwable) { }
            prev?.uncaughtException(t, e)
        }
        Fonts.install(this)
        // TV boxes: keep the USB port (air mouse dongle) alive while the screen is off, without waiting for the accessibility service
        try { Power.keepUsbAwake(this) } catch (e: Exception) { }
        // a private build can carry the AI keys in assets/keys.txt (never in the public repo): taken once, when none are set
        try {
            if ((getSystemService(android.os.UserManager::class.java)).isUserUnlocked) {
                val p = getSharedPreferences("glass", MODE_PRIVATE)
                if (p.getString("gemini_key", "").isNullOrBlank() && p.getString("groq_key", "").isNullOrBlank()) {
                    val e = p.edit()
                    assets.open("keys.txt").bufferedReader().readLines().forEach { l ->
                        val k = l.substringBefore("=").trim(); val v = l.substringAfter("=", "").trim()
                        if (k in setOf("gemini_key", "groq_key") && v.isNotEmpty()) e.putString(k, v)
                    }
                    e.apply()
                }
            }
        } catch (e: Exception) { }
        // the mouse pointer (air mouse) as a small glass arrow in every Glass screen
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: android.app.Activity) {
                val d = a.window?.decorView ?: return
                d.post { (d as? android.view.ViewGroup)?.let { Pointer.apply(it) } }
            }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityStarted(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivityStopped(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
    }
}

/** Glass mouse pointer: frosted arrow with a light rim and a soft shadow. Views without their own icon inherit it from the root. */
object Pointer {
    private var icon: android.view.PointerIcon? = null
    fun apply(root: android.view.ViewGroup) {
        val i = icon ?: make(root.resources.displayMetrics.widthPixels / 1280f).also { icon = it }
        root.pointerIcon = i
        fun walk(v: android.view.View) {   // views with their own default arrow would hide it
            if (v.pointerIcon != null && v !== root) v.pointerIcon = i
            if (v is android.view.ViewGroup) for (k in 0 until v.childCount) walk(v.getChildAt(k))
        }
        walk(root)
    }
    private fun make(s: Float): android.view.PointerIcon {
        val z = maxOf(1f, s) * 0.85f
        val w = (26 * z).toInt(); val h = (34 * z).toInt()
        val b = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b)
        val path = android.graphics.Path().apply {
            moveTo(3 * z, 2 * z); lineTo(3 * z, 26 * z); lineTo(9.5f * z, 20 * z); lineTo(14 * z, 30 * z)
            lineTo(18 * z, 28.3f * z); lineTo(13.6f * z, 18.6f * z); lineTo(22 * z, 18.6f * z); close()
        }
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        p.color = 0x66000000; p.maskFilter = android.graphics.BlurMaskFilter(2.5f * z, android.graphics.BlurMaskFilter.Blur.NORMAL)
        c.save(); c.translate(0.8f * z, 1.4f * z); c.drawPath(path, p); c.restore(); p.maskFilter = null
        p.shader = android.graphics.LinearGradient(0f, 0f, w * .6f, h.toFloat(), 0xF2FFFFFF.toInt(), 0xCCDDE6F5.toInt(), android.graphics.Shader.TileMode.CLAMP)
        c.drawPath(path, p)
        p.shader = null; p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = 1.3f * z; p.strokeJoin = android.graphics.Paint.Join.ROUND
        p.color = 0xCC1B2230.toInt(); c.drawPath(path, p)
        return android.view.PointerIcon.create(b, 3 * z, 2 * z)
    }
}

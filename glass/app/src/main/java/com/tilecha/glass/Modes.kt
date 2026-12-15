package com.tilecha.glass

import android.content.Context
import android.content.Intent
import android.provider.Settings
import kotlin.concurrent.thread

/**
 * Two launchers, one at a time. In Glass mode the stock launcher is stopped (it held ~100 MB) and is sent back if it
 * comes up by itself. In stock mode Glass is the one stopped: no accessibility service, no mic watcher, no boot start;
 * the stock launcher is HOME. The way back is the Glass icon in the stock launcher's app list.
 * The stock launcher is never disabled: it is the safety net if Glass fails (disabling it once bricked a TV).
 */
object LauncherMode {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE)
    /** CVTE: the stock launcher's "Приложения" tile opens com.stark.store.AppList (disabled as junk in Glass mode). */
    private val STOCK_NEEDS = listOf("com.stark.store")
    fun isStock(ctx: Context) = prefs(ctx).getString("launcher_mode", "glass") == "stock"

    private fun homeOf(ctx: Context, pkg: String): String? = ctx.packageManager.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0).firstOrNull { it.activityInfo.packageName == pkg }
        ?.activityInfo?.let { "${it.packageName}/${it.name}" }

    /** Switches to the stock launcher and stops Glass completely. */
    fun toStock(ctx: Context, onFail: (String) -> Unit) {
        val app = ctx.applicationContext
        val stock = GlassAccess.stockLaunchers(app).firstOrNull() ?: return onFail("no stock launcher")
        val comp = homeOf(app, stock) ?: return onFail("no home activity")
        prefs(app).edit().putString("launcher_mode", "stock").commit()
        thread {
            Shell.run(app, "cmd package set-home-activity $comp")
            // the stock launcher's own app list (and with it the Glass icon, the way back) lives in these packages
            val off = Shell.run(app, "pm list packages -d")?.lines()?.map { it.removePrefix("package:").trim() }?.toSet() ?: emptySet()
            val need = STOCK_NEEDS.filter { it in off }
            for (p in need) Shell.run(app, "pm enable $p")
            prefs(app).edit().putStringSet("stock_enabled", need.toSet()).commit()
            // our accessibility service off, or the system would keep Glass running
            try {
                val cr = app.contentResolver
                val list = (Settings.Secure.getString(cr, "enabled_accessibility_services") ?: "").split(':')
                    .filter { it.isNotBlank() && !it.startsWith("${app.packageName}/") }
                Settings.Secure.putString(cr, "enabled_accessibility_services", list.joinToString(":"))
                if (list.isEmpty()) Settings.Secure.putString(cr, "accessibility_enabled", "0")
            } catch (e: SecurityException) { }
            GlassAccess.oldAllowed = true
            try { app.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(stock).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { }
            // stop ourselves a moment later, from a shell that outlives us
            Shell.run(app, "nohup sh -c 'sleep 2; am force-stop ${app.packageName}' >/dev/null 2>&1 &")
        }
    }

    /** Back to Glass (it was opened from the stock launcher): Glass is HOME again and the stock launcher is stopped. */
    fun toGlass(ctx: Context) {
        val app = ctx.applicationContext
        prefs(app).edit().putString("launcher_mode", "glass").commit()
        thread {
            Shell.run(app, "cmd package set-home-activity ${app.packageName}/${MainActivity::class.java.name}")
            for (p in prefs(app).getStringSet("stock_enabled", null) ?: emptySet()) Shell.run(app, "pm disable-user --user 0 $p")
            prefs(app).edit().remove("stock_enabled").apply()
            Thread.sleep(1500)
            stopStock(app)
        }
    }

    /** The stock launcher out of memory (it starts again only when opened on purpose). */
    fun stopStock(ctx: Context) {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        for (p in GlassAccess.stockLaunchers(ctx)) if (Shell.run(ctx, "am force-stop $p") == null) try { am.killBackgroundProcesses(p) } catch (e: Exception) { }
    }
}

/**
 * Packages we turned off stay off: something on this firmware re-enabled Google Play services once (2026-12-14).
 * Checked now and then from the home screen; the installer, the task manager and "turn back on" keep the list.
 */
object KeepOff {
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE)
    fun list(ctx: Context): Set<String> = prefs(ctx).getStringSet("keep_off", null) ?: emptySet()
    fun add(ctx: Context, pkgs: Collection<String>) { prefs(ctx).edit().putStringSet("keep_off", HashSet(list(ctx) + pkgs)).apply() }
    fun remove(ctx: Context, pkgs: Collection<String>) { prefs(ctx).edit().putStringSet("keep_off", HashSet(list(ctx) - pkgs.toSet())).apply() }

    /** Call from a worker thread. First run: remembers what is disabled now. Then turns back off what came back on. */
    fun enforce(ctx: Context, force: Boolean = false) {
        val p = prefs(ctx)
        if (LauncherMode.isStock(ctx)) return
        if (!force && System.currentTimeMillis() - p.getLong("keep_off_t", 0) < 10 * 60_000L) return
        p.edit().putLong("keep_off_t", System.currentTimeMillis()).apply()
        if (!p.contains("keep_off")) {
            val now = Shell.run(ctx, "pm list packages -d")?.lines()?.map { it.removePrefix("package:").trim() }?.filter { it.isNotEmpty() } ?: return
            add(ctx, now); return
        }
        // Google Play services came back on here more than once (seeded while on): on a TV with under 1.5 GB of RAM keep them off too
        if (!p.getBoolean("ko_google", false)) {
            p.edit().putBoolean("ko_google", true).apply()
            val mem = android.app.ActivityManager.MemoryInfo().also { (ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(it) }
            if (mem.totalMem < 1536L shl 20 && p.getInt("setup_profile", 0) < 2) add(ctx, Installer.GOOGLE)
        }
        val want = list(ctx).filter { !GlassAccess.stockLaunchers(ctx).contains(it) && it != ctx.packageName }
        if (want.isEmpty()) return
        val enabled = Shell.run(ctx, "pm list packages -e")?.lines()?.map { it.removePrefix("package:").trim() }?.toSet() ?: return
        for (pkg in want) if (pkg in enabled) {
            android.util.Log.i("Glass", "keep off: $pkg came back on, disabling again")
            Shell.run(ctx, "pm disable-user --user 0 $pkg")
        }
    }
}

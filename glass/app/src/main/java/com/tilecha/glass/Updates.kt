package com.tilecha.glass

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Installing APKs the ordinary way: Android's own install window (the user presses «Установить»).
 * Needs no debugging and no special rights, only "install unknown apps" allowed for Glass.
 */
object Pkg {
    private const val ACTION = "com.tilecha.glass.INSTALL_STATUS"

    fun canInstall(ctx: Context) = Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()
    /** The settings page where the user allows Glass to install apps. */
    fun allowIntent(ctx: Context) = Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Installs one app from its APK files (one file, or a base + splits). Blocks until done; null = installed, else the reason. Call from a worker thread. */
    fun install(ctx: Context, files: List<File>): String? {
        if (files.isEmpty()) return "no files"
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val id = try { pi.createSession(params) } catch (e: Exception) { return e.message ?: "session" }
        val done = CountDownLatch(1); var result: String? = "cancelled"
        val rx = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                if (i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != id) return
                when (val st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        @Suppress("DEPRECATION") val confirm = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                        try { c.startActivity(confirm!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { result = "no install window"; done.countDown() }
                    }
                    PackageInstaller.STATUS_SUCCESS -> { result = null; done.countDown() }
                    else -> { result = i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $st"; done.countDown() }
                }
            }
        }
        ctx.registerReceiver(rx, IntentFilter(ACTION))
        try {
            pi.openSession(id).use { s ->
                files.forEachIndexed { k, f ->
                    s.openWrite("p$k.apk", 0, f.length()).use { o -> f.inputStream().use { it.copyTo(o) }; s.fsync(o) }
                }
                val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val cb = PendingIntent.getBroadcast(ctx, id, Intent(ACTION).setPackage(ctx.packageName), flags or PendingIntent.FLAG_UPDATE_CURRENT)
                s.commit(cb.intentSender)
            }
            // the user may take a while to press the button; a session that is never confirmed ends here
            if (!done.await(10, TimeUnit.MINUTES)) result = "timeout"
        } catch (e: Exception) {
            result = e.message ?: e.javaClass.simpleName
            try { pi.abandonSession(id) } catch (x: Exception) { }
        } finally { try { ctx.unregisterReceiver(rx) } catch (e: Exception) { } }
        return result
    }

    /** Silently over the TV's own debugging link when it is on, otherwise through the install window. */
    fun installAny(ctx: Context, files: List<File>): String? =
        if (files.size == 1 && Shell.available(ctx)) Shell.install(ctx, files[0]).let { if (it == "no adb link") install(ctx, files) else it }
        else install(ctx, files)
}

/**
 * New versions from the project's GitHub releases: tag "v1.<versionCode>", asset Glass.apk.
 * Checked at most once a day; each new version is announced once; settings can check and update at any time.
 */
object Updater {
    const val REPO = "Tilecha/glass-tv-launcher"
    data class Rel(val code: Int, val name: String, val url: String, val notes: String)

    fun current(ctx: Context): Int = try {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt() else @Suppress("DEPRECATION") pi.versionCode
    } catch (e: Exception) { 0 }

    /** The latest release, or null (no network, no release). Worker thread. */
    fun latest(): Rel? = try {
        val c = URL("https://api.github.com/repos/$REPO/releases/latest").openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 8000; c.setRequestProperty("Accept", "application/vnd.github+json")
        val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        val tag = j.optString("tag_name")
        val code = tag.substringAfterLast('.').filter { it.isDigit() }.toIntOrNull() ?: 0
        val assets = j.optJSONArray("assets")
        var url = ""
        if (assets != null) for (i in 0 until assets.length()) assets.getJSONObject(i).let { if (it.optString("name").equals("Glass.apk", true)) url = it.optString("browser_download_url") }
        if (code > 0 && url.isNotEmpty()) Rel(code, tag.removePrefix("v"), url, j.optString("body").take(600)) else null
    } catch (e: Exception) { null }

    /** Once a day: a newer release that was not announced yet. */
    fun checkDaily(ctx: Context): Rel? {
        val p = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE)
        if (!p.getBoolean("upd_auto", true)) return null
        if (System.currentTimeMillis() - p.getLong("upd_t", 0) < 20 * 3600_000L) return null
        p.edit().putLong("upd_t", System.currentTimeMillis()).apply()
        val r = latest() ?: return null
        if (r.code <= current(ctx) || p.getInt("upd_seen", 0) >= r.code) return null
        p.edit().putInt("upd_seen", r.code).apply()
        return r
    }

    /** Downloads and installs [r]. Worker thread; null = done (the app restarts), else the reason. */
    fun install(ctx: Context, r: Rel, progress: (Int) -> Unit): String? {
        val f = File(ctx.cacheDir, "update.apk")
        try {
            var u = URL(r.url); var c: HttpURLConnection
            var hops = 0
            while (true) {   // GitHub hands the file out through a redirect to its storage
                c = u.openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false; c.connectTimeout = 10000; c.readTimeout = 20000
                if (c.responseCode in 300..399 && hops++ < 5) { u = URL(u, c.getHeaderField("Location")); c.disconnect(); continue }
                break
            }
            val total = c.contentLengthLong
            c.inputStream.use { i -> f.outputStream().use { o ->
                val buf = ByteArray(64 * 1024); var n: Int; var got = 0L; var last = -1
                while (i.read(buf).also { n = it } > 0) { o.write(buf, 0, n); got += n
                    if (total > 0) { val pc = (got * 100 / total).toInt(); if (pc != last) { last = pc; progress(pc) } } }
            } }
        } catch (e: Exception) { f.delete(); return e.message ?: "download" }
        // the file must really be a newer Glass signed like this one, or Android refuses it anyway; check before asking the user
        val info = ctx.packageManager.getPackageArchiveInfo(f.path, 0)
        if (info?.packageName != ctx.packageName) { f.delete(); return "not a Glass APK" }
        return Pkg.installAny(ctx, listOf(f)).also { f.delete() }
    }
}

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
    fun allowIntent(ctx: Context) = (if (Build.VERSION.SDK_INT >= 26) Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))
        else Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Installs one app from its APK files (one file, or a base + splits). Blocks until done; null = installed, else the reason. Call from a worker thread. */
    fun install(ctx: Context, files: List<File>): String? {
        if (files.isEmpty()) return "no files"
        tooNew(ctx, files)?.let { return it }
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

    /** The reason an APK cannot work on this Android (its minimum version is newer), or null. On old Android the install
     *  window shows only "parse error" and never reports back, so this is checked first. */
    fun tooNew(ctx: Context, files: List<File>): String? {
        val base = files.firstOrNull { f -> ctx.packageManager.getPackageArchiveInfo(f.path, 0)?.let { it.splitNames.isNullOrEmpty() } == true }
            ?: files.firstOrNull() ?: return null
        val info = ctx.packageManager.getPackageArchiveInfo(base.path, 0)
            ?: return AiSession.L("не подходит к этой версии Android", "не підходить до цієї версії Android")
        val min = info.applicationInfo?.minSdkVersion ?: 0
        return if (min > Build.VERSION.SDK_INT) AiSession.L("нужен Android ", "потрібен Android ") + androidName(min) + AiSession.L(", здесь ", ", тут ") + Build.VERSION.RELEASE else null
    }
    private fun androidName(sdk: Int) = when (sdk) { 24 -> "7"; 25 -> "7.1"; 26 -> "8"; 27 -> "8.1"; 28 -> "9"; 29 -> "10"; 30 -> "11"; 31 -> "12"; 32 -> "12L"; 33 -> "13"; 34 -> "14"; 35 -> "15"; else -> "API $sdk" }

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
    /** Why the last check failed, in words (for the message). */
    @Volatile var lastError: String? = null
    fun latest(): Rel? = try {
        lastError = null
        // the release page redirect names the tag: no API call (the API allows 60 requests an hour per network)
        val c = Net.open("https://github.com/$REPO/releases/latest", 10000, 10000)
        val rc = c.responseCode; val loc = c.getHeaderField("Location").orEmpty(); c.disconnect()
        var tag = loc.substringAfter("/releases/tag/", "")
        // some networks or old Android stacks give no redirect here: ask the API instead
        if (tag.isEmpty()) try {
            val a = Net.follow("https://api.github.com/repos/$REPO/releases/latest", 10000, 10000)
            tag = org.json.JSONObject(a.inputStream.bufferedReader().readText()).optString("tag_name"); a.disconnect()
        } catch (e: Exception) { android.util.Log.i("Glass", "update api: $e") }
        if (tag.isEmpty()) android.util.Log.i("Glass", "update check: HTTP $rc, location '$loc'")
        val code = tag.substringAfterLast('.').filter { it.isDigit() }.toIntOrNull() ?: 0
        if (code > 0) Rel(code, tag.removePrefix("v"), "https://github.com/$REPO/releases/download/$tag/Glass.apk", "")
        else { lastError = "no release (HTTP $rc)"; null }
    } catch (e: Exception) { lastError = Net.explain(e); android.util.Log.i("Glass", "update check: $e"); null }

    /** Once a day: a newer release that was not announced yet. */
    fun checkDaily(ctx: Context): Rel? {
        val p = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE)
        if (!p.getBoolean("upd_auto", true)) return null
        if (System.currentTimeMillis() - p.getLong("upd_t", 0) < 20 * 3600_000L) return null
        p.edit().putLong("upd_t", System.currentTimeMillis()).apply()
        val r = latest() ?: return null
        if (r.code <= current(ctx) || p.getInt("upd_seen", 0) >= r.code) return null
        return r
    }

    /** Downloads and installs [r]. Worker thread; null = done (the app restarts), else the reason. */
    fun install(ctx: Context, r: Rel, progress: (Int) -> Unit): String? {
        val f = File(ctx.cacheDir, "update.apk")
        try {
            val c = Net.follow(r.url, 10000, 20000)   // GitHub hands the file out through a redirect to its storage
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
            val total = c.contentLengthLong
            c.inputStream.use { i -> f.outputStream().use { o ->
                val buf = ByteArray(64 * 1024); var n: Int; var got = 0L; var last = -1
                while (i.read(buf).also { n = it } > 0) { o.write(buf, 0, n); got += n
                    if (total > 0) { val pc = (got * 100 / total).toInt(); if (pc != last) { last = pc; progress(pc) } } }
            } }
        } catch (e: Exception) { f.delete(); return Net.explain(e) }
        // the file must really be a newer Glass signed like this one, or Android refuses it anyway; check before asking the user
        val info = ctx.packageManager.getPackageArchiveInfo(f.path, 0)
        if (info?.packageName != ctx.packageName) { f.delete(); return "not a Glass APK" }
        return Pkg.installAny(ctx, listOf(f)).also { f.delete() }
    }
}

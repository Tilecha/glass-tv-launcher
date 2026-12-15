package com.tilecha.glass

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Installer: turns a stock TV into the Glass setup. Everything goes through the TV's own adb (Shell), so it needs
 * no root: removes junk (pm disable-user, reversible), applies settings, downloads the apps from their official
 * pages (GitHub releases, F-Droid, VideoLAN) and installs them. A USB stick with a GlassSetup folder adds offline
 * copies (apk/<package>.apk or apk/<package>/ with splits) and the owner's own APKs (folder "мои APK").
 * Profiles: weak (default) / medium / strong; they differ in what is turned off and how heavy the effects are.
 */
object Installer {
    class App(val pkg: String, val name: String, val src: String, val pick: String = "")

    /** In install order: if space runs out, what comes first matters most. src: gh:<repo>, fdroid, vlc, usb. */
    val APPS = listOf(
        App("com.tilecha.helper", "TV Helper", "asset"),
        App("org.liskovsoft.androidtv.rukeyboard", "LeanKey (клавиатура)", "gh:yuliskov/LeanKeyboard"),
        App("org.smarttube.stable", "SmartTube (YouTube)", "gh:yuliskov/SmartTube", "SmartTube_stable"),
        App("org.videolan.vlc", "VLC", "vlc"),
        App("com.github.olga_yakovleva.rhvoice.android", "RHVoice (голос)", "fdroid"),
        App("me.zhanghai.android.files", "Material Files", "gh:zhanghai/MaterialFiles", "universal"),
        App("com.aurora.store", "Aurora Store", "fdroid"),
        App("ch.protonvpn.android", "Proton VPN", "gh:ProtonVPN/android-app", "vanilla-direct"),
        App("com.limelight", "Moonlight", "gh:moonlight-stream/moonlight-android", "nonRoot"),
        App("com.phlox.tvwebbrowser", "TV Bro", "gh:truefedex/tv-bro", "geckoExcluded"),
        App("com.fgl27.twitch", "Twitch (SmartTV Client)", "gh:fgl27/SmartTwitchTV"),
        App("de.szalkowski.activitylauncher", "Activity Launcher", "gh:ActivityLauncher/ActivityLauncher", "noads"),
        App("com.spotify.tv.android", "Spotify", "usb"))

    /** Junk on this kind of TV (CVTE/MediaTek firmware + Android TV leftovers). All of it comes back with pm enable. */
    private val JUNK = listOf(
        "com.cvte.tv.pictorial", "com.stark.store", "com.dczn.rro.starkstore", "com.cvte.tv.weather", "com.cvte.tv.systemupgrade",
        "com.cvte.tv.ucservice", "com.cvte.tv.steward", "com.seraphic.openinet.cvte", "com.mediatek.android.leanbacklauncher.partnercustomizer",
        "com.google.android.apps.wellbeing", "com.google.android.feedback", "com.google.android.gms.location.history", "com.android.printspooler",
        "com.android.traceur", "com.google.android.apps.restore", "com.google.android.youtube.tv", "com.dacheng.factory.at",
        "com.maxhub.screenshare.server.tv", "com.screenshare.platform", "com.cvte.dssshare.dlna", "com.cvte.tv.burn", "com.cvte.factory.at",
        "com.cvte.license.at", "fusion.android.tv.demo", "com.mstar.android.tv.disclaimercustomization", "com.android.dreams.basic",
        "com.android.providers.calendar", "com.google.android.syncadapters.contacts", "com.google.android.partnersetup",
        "com.google.android.onetimeinitializer", "com.android.backupconfirm", "com.android.localtransport", "com.android.sharedstoragebackup",
        "com.android.wallpaperbackup", "com.android.hotspot2.osulogin", "com.android.companiondevicemanager", "com.android.dynsystem",
        "com.android.cts.ctsshim", "com.android.cts.priv.ctsshim", "com.android.wallpaperpicker")
    /** Google Play and its services: ~250 MB of RAM. Off on weak and medium TVs (Aurora Store installs apps instead). */
    val GOOGLE = listOf("com.google.android.gms", "com.android.vending", "com.google.android.gsf")
    private val COMPONENTS = listOf("com.cvte.tv.launcher.space/com.cvte.myou.update.DownLoadService",
        "com.mediatek.tv.service/com.mediatek.wwtv.tvrecommendation.RecommendationService")
    /** Never turned off, whatever a list says: the stock launcher is the way back if ours fails (disabling it once bricked a TV). */
    private fun protectedPkg(p: String) = p == "com.cvte.tv.launcher.space" || p.contains("launcher") || p == "com.android.systemui" ||
        p == "com.android.settings" || p.startsWith("com.cvte.tv.setting") || p.contains("tvservice") || p == "com.tilecha.glass"

    const val RESERVE = 300L shl 20   // keep this much free on /data

    private fun sh(ctx: Context, c: String) = Shell.run(ctx, c) ?: ""

    fun freeBytes(ctx: Context): Long = try { android.os.StatFs("/data").availableBytes } catch (e: Exception) { 0L }
    fun ramMb(ctx: Context): Long {
        val mi = android.app.ActivityManager.MemoryInfo(); (ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(mi)
        return mi.totalMem shr 20
    }
    fun installed(ctx: Context, pkg: String) = try { ctx.packageManager.getPackageInfo(pkg, 0); true } catch (e: Exception) { false }

    // ---------- where to get each app ----------
    private fun http(url: String, follow: Boolean = true): HttpURLConnection {
        var u = url
        repeat(6) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 12000; c.readTimeout = 20000; c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "GlassSetup")
            val code = c.responseCode
            if (follow && code in 300..399) { u = URL(URL(u), c.getHeaderField("Location")).toString(); c.disconnect(); return@repeat }
            return c
        }
        throw java.io.IOException("too many redirects")
    }
    private fun text(url: String) = http(url).let { c -> c.inputStream.bufferedReader().use { it.readText() }.also { c.disconnect() } }

    private val ABIS = Build.SUPPORTED_ABIS.toList()
    private val ALL_ABIS = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
    /** The APK that fits this TV: its own ABI first, then universal, then one built for no particular ABI. */
    private fun choose(names: List<String>, pick: String): String? {
        val c = names.filter { pick.isEmpty() || it.contains(pick, true) }.ifEmpty { return null }
        for (a in ABIS) c.firstOrNull { it.contains(a) }?.let { return it }
        c.firstOrNull { it.contains("universal", true) }?.let { return it }
        return c.firstOrNull { n -> ALL_ABIS.none { n.contains(it) } }
    }

    fun url(a: App): String? { return when {
        a.src.startsWith("gh:") -> {
            val repo = a.src.removePrefix("gh:")
            var page = "https://github.com/$repo/releases/latest"; var tag: String? = null
            for (i in 0 until 4) {   // the repo may have been renamed: follow until the tag page
                val c = http(page, follow = false); val loc = c.getHeaderField("Location"); c.disconnect()
                if (loc == null) break
                if ("/releases/tag/" in loc) { tag = loc.substringAfter("/releases/tag/"); page = loc; break }
                page = URL(URL(page), loc).toString()
            }
            val t = tag ?: return null
            val base = page.substringBefore("/releases/tag/")
            val html = text("$base/releases/expanded_assets/$t")
            val hrefs = Regex("href=\"([^\"]+\\.apk)\"").findAll(html).map { it.groupValues[1] }.toList()
            choose(hrefs, a.pick)?.let { URL(URL("https://github.com/"), it).toString() }
        }
        a.src == "fdroid" -> {
            val j = JSONObject(text("https://f-droid.org/api/v1/packages/${a.pkg}"))
            "https://f-droid.org/repo/${a.pkg}_${j.getLong("suggestedVersionCode")}.apk"
        }
        a.src == "vlc" -> {
            val c = http("https://get.videolan.org/vlc-android/last/"); val base = c.url.toString()
            val html = c.inputStream.bufferedReader().use { it.readText() }; c.disconnect()
            val hrefs = Regex("href=\"([^\"]+\\.apk)\"").findAll(html).map { it.groupValues[1] }.toList()
            choose(hrefs, "")?.let { URL(URL(base), it).toString() }
        }
        else -> null
    } }

    private fun download(url: String, to: File, progress: (Int) -> Unit) {
        val c = http(url)
        if (c.responseCode !in 200..299) throw java.io.IOException("HTTP ${c.responseCode}")
        val len = c.contentLengthLong
        c.inputStream.use { inp -> to.outputStream().use { out ->
            val buf = ByteArray(64 * 1024); var done = 0L; var last = -1
            while (true) { val n = inp.read(buf); if (n < 0) break; out.write(buf, 0, n); done += n
                if (len > 0) { val pc = (done * 100 / len).toInt(); if (pc != last && pc % 10 == 0) { last = pc; progress(pc) } } }
        } }
        c.disconnect()
    }

    /** The USB stick's GlassSetup folder, as the shell sees it (apps cannot read USB on Android 11 without asking). */
    fun usbDir(ctx: Context): String? = sh(ctx, "for d in /storage/*/GlassSetup /mnt/media_rw/*/GlassSetup; do [ -d \"\$d\" ] && echo \"\$d\" && break; done").trim().lines().firstOrNull { it.startsWith("/") }

    /** Installs an APK (or a folder of split APKs) that sits on the USB stick. */
    private fun installFromUsb(ctx: Context, path: String): String {
        val q = "'" + path.replace("'", "'\\''") + "'"
        val script = "if [ -d $q ]; then sid=\$(pm install-create -r -g | sed 's/[^0-9]//g'); for f in $q/*.apk; do " +
            "cat \"\$f\" | pm install-write -S \$(stat -c %s \"\$f\") \$sid \$(basename \"\$f\") - >/dev/null; done; pm install-commit \$sid; " +
            "else cat $q | pm install -r -g -S \$(stat -c %s $q); fi"   // streamed: system_server cannot open files on the stick
        return sh(ctx, script).trim()
    }

    /** CVTE boot logo (bootloader) and boot animation, where this firmware keeps them on writable partitions. */
    private val BOOT_FILES = listOf("bootanimation.zip" to "/vendor/tvconfig/bootanimation.zip", "boot0.jpg" to "/vendor/cusdata/bsp/common/misc/boot0.jpg")

    /**
     * Glass boot screens from the stick (GlassSetup/boot/), only onto files that already exist at the CVTE paths.
     * Needs root (adbd restarts as root on userdebug firmware). Originals go to /data/local/tmp/bak/boot first.
     */
    private fun bootScreens(ctx: Context, usb: String, log: (String) -> Unit, L: (String, String) -> String) {
        val have = BOOT_FILES.filter { (f, _) -> sh(ctx, "[ -f '$usb/boot/$f' ] && echo y").trim() == "y" }
        if (have.isEmpty()) return
        log(L("   загрузочный экран Glass…", "   завантажувальний екран Glass…"))
        if (!Shell.root(ctx)) { log(L("   – загрузочный экран: нет прав (прошивка не userdebug)", "   – завантажувальний екран: немає прав (прошивка не userdebug)")); return }
        var done = 0
        for ((f, dst) in have) {
            if (sh(ctx, "[ -f $dst ] && echo y").trim() != "y") continue   // another firmware layout: leave it alone
            sh(ctx, "mkdir -p /data/local/tmp/bak/boot; cp -n $dst /data/local/tmp/bak/boot/")
            val need = sh(ctx, "stat -c %s '$usb/boot/$f'").trim().toLongOrNull() ?: continue
            val old = sh(ctx, "stat -c %s $dst").trim().toLongOrNull() ?: 0
            val free = sh(ctx, "df -k ${dst.substringBeforeLast('/')} | tail -1").trim().split(Regex("\\s+")).getOrNull(3)?.toLongOrNull()?.times(1024) ?: 0
            if (free + old < need + (512 shl 10)) { log(L("   – $f: мало места на разделе", "   – $f: мало місця на розділі")); continue }
            val r = sh(ctx, "cat '$usb/boot/$f' > $dst && sync && cmp -s '$usb/boot/$f' $dst && echo ok")
            if (r.contains("ok")) done++
            else { sh(ctx, "cat /data/local/tmp/bak/boot/${dst.substringAfterLast('/')} > $dst; sync"); log("   ✗ $f") }
        }
        if (done > 0) log(L("   ✓ загрузочный экран Glass (оригинал в /data/local/tmp/bak/boot)", "   ✓ завантажувальний екран Glass (оригінал у /data/local/tmp/bak/boot)"))
        mpoolLogo(ctx, usb, log, L)
    }


    /**
     * The bootloader logo (the first picture at power-on, MANTA on this board) lives in the MStar MPOOL partition, not in a file:
     * a table of (offset, size, CRC32) entries, the logo JPEG is entry 0 at byte 0x118, the table itself has a CRC32 at 0x114.
     * The new picture is padded to exactly the old size with JPEG comment segments, so no other entry moves; only the two CRCs change.
     * Anything that does not look exactly like that layout is left alone. Backup: /data/local/tmp/bak/boot/mpool_p2.img.
     */
    private fun mpoolLogo(ctx: Context, usb: String, log: (String) -> Unit, L: (String, String) -> String) {
        val dev = "/dev/block/by-name/MPOOL"
        if (sh(ctx, "[ -e $dev ] && [ -f '$usb/boot/logo.jpg' ] && echo y").trim() != "y") return
        val dir = ctx.filesDir.absolutePath; val uid = android.os.Process.myUid()
        sh(ctx, "mkdir -p /data/local/tmp/bak/boot; [ -f /data/local/tmp/bak/boot/mpool_p2.img ] || dd if=$dev of=/data/local/tmp/bak/boot/mpool_p2.img 2>/dev/null; " +
            "dd if=$dev of=$dir/mpool.img bs=4096 count=64 2>/dev/null; cat '$usb/boot/logo.jpg' > $dir/logo.jpg; chown $uid:$uid $dir/mpool.img $dir/logo.jpg; chmod 600 $dir/mpool.img $dir/logo.jpg")
        val img = try { java.io.File(dir, "mpool.img").readBytes() } catch (e: Exception) { null }
        val jpg = try { java.io.File(dir, "logo.jpg").readBytes() } catch (e: Exception) { null }
        java.io.File(dir, "logo.jpg").delete()
        fun crc(b: ByteArray, off: Int, len: Int) = java.util.zip.CRC32().apply { update(b, off, len) }.value
        fun le(b: ByteArray, i: Int) = (b[i].toLong() and 0xFF) or ((b[i + 1].toLong() and 0xFF) shl 8) or ((b[i + 2].toLong() and 0xFF) shl 16) or ((b[i + 3].toLong() and 0xFF) shl 24)
        fun put(b: ByteArray, i: Int, v: Long) { for (k in 0..3) b[i + k] = (v shr (8 * k)).toByte() }
        val len = img?.let { le(it, 4).toInt() } ?: 0
        val sane = img != null && jpg != null && img.size == 64 * 4096 && le(img, 0) == 0x118L && len in 4096..(img.size - 0x118) &&
            img[0x118] == 0xFF.toByte() && img[0x119] == 0xD8.toByte() && crc(img, 0x118, len) == le(img, 8) && crc(img, 0, 0x114) == le(img, 0x114) &&
            jpg.size >= 4 && jpg[0] == 0xFF.toByte() && jpg[1] == 0xD8.toByte() && jpg.size + 4 <= len
        if (!sane) { java.io.File(dir, "mpool.img").delete(); log(L("   – логотип включения: другая прошивка, не трогаю", "   – логотип увімкнення: інша прошивка, не чіпаю")); return }
        img!!; jpg!!
        // the picture padded to the slot size: SOI, comment segments, then the rest of the JPEG
        val out = java.io.ByteArrayOutputStream(len)
        out.write(jpg, 0, 2)
        var pad = len - jpg.size
        while (pad > 0) {
            var seg = minOf(pad, 65535 + 2)
            if (pad - seg in 1..3) seg -= 4
            val body = seg - 4
            out.write(0xFF); out.write(0xFE); out.write(((body + 2) shr 8) and 255); out.write((body + 2) and 255)
            repeat(body) { out.write(0x20) }
            pad -= seg
        }
        out.write(jpg, 2, jpg.size - 2)
        val nj = out.toByteArray()
        if (nj.size != len) { log("   ✗ logo size"); return }
        if (java.util.Arrays.equals(nj, img.copyOfRange(0x118, 0x118 + len))) { log(L("   ✓ логотип включения уже заменён", "   ✓ логотип увімкнення вже замінено")); return }
        val q = img.copyOf()
        System.arraycopy(nj, 0, q, 0x118, len)
        put(q, 8, crc(q, 0x118, len)); put(q, 0x114, crc(q, 0, 0x114))
        val nf = java.io.File(dir, "mpool_new.img"); nf.writeBytes(q)
        val r = sh(ctx, "dd if=$dir/mpool_new.img of=$dev bs=4096 count=64 2>/dev/null; sync; echo 3 > /proc/sys/vm/drop_caches; dd if=$dev bs=4096 count=64 2>/dev/null | cmp -s - $dir/mpool_new.img && echo ok")
        if (!r.contains("ok")) {
            sh(ctx, "dd if=/data/local/tmp/bak/boot/mpool_p2.img of=$dev bs=4096 count=64 2>/dev/null; sync")
            log(L("   ✗ логотип включения не записался, вернул как было", "   ✗ логотип увімкнення не записався, повернув як було"))
        } else log(L("   ✓ логотип включения заменён (оригинал в /data/local/tmp/bak/boot/mpool_p2.img)", "   ✓ логотип увімкнення замінено (оригінал у /data/local/tmp/bak/boot/mpool_p2.img)"))
        nf.delete(); java.io.File(dir, "mpool.img").delete()
    }
    // ---------- the run ----------
    fun run(ctx: Context, profile: Int, log: (String) -> Unit) {
        val p = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE)
        fun L(ru: String, uk: String) = when (p.getString("lang", "ru")) { "uk" -> uk; "en" -> En.t(ru); else -> ru }
        log(L("Подключаюсь к системе телевизора…", "Підключаюся до системи телевізора…"))
        if (Shell.run(ctx, "echo ok")?.contains("ok") != true) {
            log(L("✗ Нет доступа. Включи в настройках ТВ «Отладка по сети» (ADB) и разреши подключение, потом запусти снова.",
                "✗ Немає доступу. Увімкни в налаштуваннях ТВ «Налагодження по мережі» (ADB) і дозволь підключення, потім запусти знову."))
            return
        }
        val me = ctx.packageName
        // 1. the launcher's own rights and role
        log(L("1/5 Права лаунчера и главный экран", "1/5 Права лаунчера і головний екран"))
        for (perm in listOf("android.permission.RECORD_AUDIO", "android.permission.CHANGE_CONFIGURATION", "android.permission.WRITE_SECURE_SETTINGS"))
            sh(ctx, "pm grant $me $perm")
        sh(ctx, "appops set $me SYSTEM_ALERT_WINDOW allow; settings put global hidden_api_policy 1")
        sh(ctx, "cmd package set-home-activity $me/.MainActivity")
        p.edit().putString("launcher_mode", "glass").apply()
        LauncherMode.stopStock(ctx)   // stays installed and enabled (safety net), just not running
        val acc = "$me/$me.GlassAccess"
        val cur = sh(ctx, "settings get secure enabled_accessibility_services").trim()
        if (acc !in cur) sh(ctx, "settings put secure enabled_accessibility_services " + (if (cur.isEmpty() || cur == "null") acc else "$cur:$acc") + "; settings put secure accessibility_enabled 1")

        // 2. junk off (remembered, so it can be undone)
        log(L("2/5 Отключаю лишнее", "2/5 Вимикаю зайве"))
        val off = (JUNK + if (profile < 2) GOOGLE else emptyList()).filterNot { protectedPkg(it) }
        val done = LinkedHashSet(p.getStringSet("setup_off", emptySet()) ?: emptySet())
        val enabled = sh(ctx, "pm list packages -e").lines().map { it.removePrefix("package:").trim() }.toSet()
        var n = 0
        for (pkg in off) if (pkg in enabled && sh(ctx, "pm disable-user --user 0 $pkg").contains("disabled")) { done.add(pkg); n++ }
        for (c in COMPONENTS) if (sh(ctx, "pm disable --user 0 $c 2>&1").contains("disabled")) done.add(c)
        if (profile == 2) for (pkg in GOOGLE) if (pkg in done) { sh(ctx, "pm enable $pkg"); done.remove(pkg) }   // strong TV: Google Play back
        p.edit().putStringSet("setup_off", done).apply()
        KeepOff.add(ctx, done.filter { "/" !in it })
        log(L("   отключено пакетов: $n", "   вимкнено пакетів: $n"))

        // 3. system settings
        log(L("3/5 Настройки системы", "3/5 Налаштування системи"))
        val anim = listOf("0", "0.5", "1")[profile]
        sh(ctx, "settings put global window_animation_scale $anim; settings put global transition_animation_scale $anim; settings put global animator_duration_scale $anim")
        sh(ctx, "settings put secure location_mode 0; settings put global wifi_scan_always_enabled 0; settings put global ble_scan_always_enabled 0")
        sh(ctx, "settings put global ntp_server pool.ntp.org; settings put global private_dns_mode hostname; settings put global private_dns_specifier dns.adguard-dns.com")
        if (sh(ctx, "getprop persist.sys.timezone").trim().let { it.isEmpty() || it.startsWith("GMT") || it.startsWith("Etc") || it == "UTC" })
            sh(ctx, "service call alarm 3 s16 Europe/Kiev")
        // launcher effects to match the TV
        p.edit().putInt("glass", listOf(2, 1, 0)[profile]).putInt("anim", if (profile == 0) 1 else 0).apply()

        // 4. apps
        log(L("4/5 Программы", "4/5 Програми"))
        val usb = usbDir(ctx)
        log(if (usb != null) L("   флешка: $usb", "   флешка: $usb") else L("   флешки с папкой GlassSetup нет, качаю из интернета", "   флешки з папкою GlassSetup немає, завантажую з інтернету"))
        val usbFiles = if (usb != null) sh(ctx, "ls -1 '$usb/apk' 2>/dev/null").lines().map { it.trim() }.filter { it.isNotEmpty() } else emptyList()
        val dir = File(ctx.cacheDir, "setup").apply { mkdirs() }
        val skipped = mutableListOf<String>()
        for (a in APPS) {
            if (installed(ctx, a.pkg)) { log("   ✓ ${a.name}"); continue }
            val local = usbFiles.firstOrNull { it == a.pkg || it == "${a.pkg}.apk" }
            try {
                val r: String? = when {
                    local != null -> installFromUsb(ctx, "$usb/apk/$local").let { if (it.contains("Success")) null else it }
                    a.src == "asset" -> {
                        val f = File(dir, "helper.apk"); ctx.assets.open("helper.apk").use { i -> f.outputStream().use { i.copyTo(it) } }
                        Shell.install(ctx, f).also { f.delete() }
                    }
                    a.src == "usb" -> { skipped.add(a.name); log(L("   – ${a.name}: нет на флешке, поставлю через Aurora Store в конце", "   – ${a.name}: немає на флешці, поставлю через Aurora Store наприкінці")); continue }
                    else -> {
                        log(L("   ↓ ${a.name}: ищу последнюю версию…", "   ↓ ${a.name}: шукаю останню версію…"))
                        val u = url(a) ?: throw java.io.IOException(L("не нашёл файл для этого телевизора", "не знайшов файл для цього телевізора"))
                        val f = File(dir, a.pkg + ".apk")
                        if (freeBytes(ctx) < RESERVE + (40L shl 20)) { skipped.add(a.name); log(L("   – ${a.name}: мало места", "   – ${a.name}: мало місця")); continue }
                        download(u, f) { pc -> log(L("     скачано $pc%", "     завантажено $pc%")) }
                        if (freeBytes(ctx) < RESERVE + f.length() * 2) { f.delete(); skipped.add(a.name); log(L("   – ${a.name}: мало места", "   – ${a.name}: мало місця")); continue }
                        Shell.install(ctx, f).also { f.delete() }
                    }
                }
                if (r == null) log("   ✓ ${a.name}") else { skipped.add(a.name); log("   ✗ ${a.name}: ${r.take(120)}") }
            } catch (e: Exception) { skipped.add(a.name); log("   ✗ ${a.name}: ${e.message?.take(120)}") }
        }
        // the owner's own APKs from the stick, as they are
        if (usb != null) {
            val mine = sh(ctx, "ls -1 '$usb/мои APK' 2>/dev/null").lines().map { it.trim() }.filter { it.endsWith(".apk", true) }
            for (f in mine) {
                val r = installFromUsb(ctx, "$usb/мои APK/$f")
                log(if (r.contains("Success")) "   ✓ $f" else "   ✗ $f: ${r.take(100)}")
            }
        }

        // 5. defaults that need the apps
        log(L("5/5 Клавиатура, голос, ИИ", "5/5 Клавіатура, голос, ШІ"))
        if (installed(ctx, "org.liskovsoft.androidtv.rukeyboard")) {
            val ime = "org.liskovsoft.androidtv.rukeyboard/com.liskovsoft.leankeyboard.ime.LeanbackImeService"
            sh(ctx, "ime enable $ime; ime set $ime")
        }
        if (installed(ctx, "com.github.olga_yakovleva.rhvoice.android")) sh(ctx, "settings put secure tts_default_synth com.github.olga_yakovleva.rhvoice.android")
        sh(ctx, "settings put secure voice_recognition_service $me/$me.GlassRecognizer")
        // AI keys from the stick: GlassSetup/keys.txt, lines "gemini_key=..." and "groq_key=..."
        if (usb != null) {
            var got = 0
            for (line in sh(ctx, "cat '$usb/keys.txt' 2>/dev/null").lines()) {
                val k = line.substringBefore('=').trim(); val v = line.substringAfter('=', "").trim()
                if ((k == "gemini_key" || k == "groq_key") && v.length > 10) { p.edit().putString(k, v).apply(); got++ }
            }
            log(if (got > 0) L("   ключи ИИ с флешки: $got", "   ключі ШІ з флешки: $got") else L("   ключей ИИ на флешке нет (keys.txt)", "   ключів ШІ на флешці немає (keys.txt)"))
        }
        if (usb != null) bootScreens(ctx, usb, log, ::L)
        p.edit().putBoolean("setup_done", true).putInt("setup_profile", profile).apply()
        dir.listFiles()?.forEach { it.delete() }

        log("")
        log(L("Готово. Свободно: ${freeBytes(ctx) shr 20} МБ.", "Готово. Вільно: ${freeBytes(ctx) shr 20} МБ."))
        if (skipped.isNotEmpty()) log(L("Не поставлено: ${skipped.joinToString()}. Их можно поставить из Aurora Store.", "Не встановлено: ${skipped.joinToString()}. Їх можна встановити з Aurora Store."))
        val noKey = p.getString("gemini_key", "").isNullOrBlank()
        log(L("Осталось вручную: войти в Proton VPN и Spotify; в RHVoice скачать голоса (Anna, Anatol)" + (if (noKey) "; ключ Gemini в настройках лаунчера." else "."),
            "Залишилось вручну: увійти в Proton VPN і Spotify; у RHVoice завантажити голоси (Anna, Anatol)" + (if (noKey) "; ключ Gemini в налаштуваннях лаунчера." else ".")))
    }

    /** Turns back on everything the installer turned off. */
    fun undo(ctx: Context): Int {
        val p = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE)
        val s = p.getStringSet("setup_off", emptySet()) ?: emptySet()
        var n = 0
        for (x in s) if (sh(ctx, "pm enable $x").contains("enabled")) n++
        KeepOff.remove(ctx, s)
        p.edit().remove("setup_off").apply()
        return n
    }
}

/** The installer screen: profile, start, undo, and a running log. */
class SetupActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private val profBtns = mutableListOf<Tile>()
    private var profile = 0
    @Volatile private var running = false
    private var S = 1f
    private fun d(v: Number) = (v.toFloat() * S).toInt()
    private val prefs by lazy { getSharedPreferences("glass", MODE_PRIVATE) }
    private fun L(ru: String, uk: String) = when (prefs.getString("lang", "ru")) { "uk" -> uk; "en" -> En.t(ru); else -> ru }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        S = GlassUi.scale(this)
        val root = GlassUi.root(this)
        // left: what it is and the choices; right: the progress, both on glass
        val title = GlassUi.text(this, S, 64, bold = true).apply { text = L("Установка и настройка", "Встановлення і налаштування") }
        root.addView(title, FrameLayout.LayoutParams(-2, -2).apply { leftMargin = d(96); topMargin = d(80) })
        val ram = Installer.ramMb(this); val free = Installer.freeBytes(this) shr 20
        val info = GlassUi.text(this, S, 26, 0xCCFFFFFF.toInt()).apply {
            setLineSpacing(0f, 1.25f)
            text = L("Память $ram МБ · свободно $free МБ. Ставит программы, отключает лишнее, настраивает систему, вписывает ключи ИИ с флешки. Всё отключённое можно вернуть.",
                "Пам'ять $ram МБ · вільно $free МБ. Ставить програми, вимикає зайве, налаштовує систему, вписує ключі ШІ з флешки. Усе вимкнене можна повернути.")
        }
        root.addView(info, FrameLayout.LayoutParams(d(820), -2).apply { leftMargin = d(96); topMargin = d(170) })

        val left = GlassUi.panel(this, S, 0xFF6B8CFF.toInt())
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(d(40), d(36), d(40), d(36)) }
        col.addView(GlassUi.text(this, S, 22, 0xB3FFFFFF.toInt(), true).apply { text = L("ПРОФИЛЬ ТЕЛЕВИЗОРА", "ПРОФІЛЬ ТЕЛЕВІЗОРА"); letterSpacing = 0.08f })
        val names = listOf(L("Слабый", "Слабкий"), L("Средний", "Середній"), L("Мощный", "Потужний"))
        val desc = listOf(
            L("Без анимаций, стекло без размытия, Google Play и его службы выключены (+250 МБ памяти).", "Без анімацій, скло без розмиття, Google Play і його служби вимкнені (+250 МБ пам'яті)."),
            L("Короткие анимации, упрощённое стекло, Google Play выключен (программы ставятся через Aurora).", "Короткі анімації, спрощене скло, Google Play вимкнено (програми ставляться через Aurora)."),
            L("Полные анимации и оптическое стекло, Google Play остаётся.", "Повні анімації й оптичне скло, Google Play залишається."))
        val descView = GlassUi.text(this, S, 24, 0xDDFFFFFF.toInt()).apply { setLineSpacing(0f, 1.25f); minLines = 2 }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        profile = prefs.getInt("setup_profile", 0)   // weak by default, as he asked
        fun setProf(i: Int) {
            profile = i
            profBtns.forEachIndexed { k, v -> v.title = (if (k == i) "✓ " else "") + names[k]; v.tint = if (k == i) 0xFF7FD69A.toInt() else 0xFF6B8CFF.toInt(); v.requestLayout(); v.invalidate() }
            descView.text = desc[i]
        }
        names.forEachIndexed { i, t ->
            val bt = GlassUi.chip(this, S, t) { setProf(i) }
            profBtns.add(bt); row.addView(bt, LinearLayout.LayoutParams(-2, d(64)).apply { marginEnd = d(18) })
        }
        col.addView(row, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(22) })
        col.addView(descView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = d(22) })
        col.addView(GlassUi.text(this, S, 22, 0xB3FFFFFF.toInt(), true).apply { text = L("ДЕЙСТВИЯ", "ДІЇ"); letterSpacing = 0.08f }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(40) })
        val acts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        val start = GlassUi.chip(this, S, L("Начать установку", "Почати встановлення"), R.drawable.ic_plus) { go() }
        acts.addView(start, LinearLayout.LayoutParams(-2, d(64)).apply { topMargin = d(22) })
        acts.addView(GlassUi.chip(this, S, L("Вернуть отключённое", "Повернути вимкнене"), R.drawable.ic_shield) {
            if (running) return@chip
            running = true; log(L("Включаю обратно…", "Вмикаю назад…"))
            thread { val n = Installer.undo(this); ui.post { running = false; log(L("Включено обратно: $n", "Увімкнено назад: $n")) } }
        }, LinearLayout.LayoutParams(-2, d(64)).apply { topMargin = d(18) })
        acts.addView(GlassUi.chip(this, S, L("Закрыть", "Закрити")) { if (!running) finish() }, LinearLayout.LayoutParams(-2, d(64)).apply { topMargin = d(18) })
        col.addView(acts)
        left.addView(col, FrameLayout.LayoutParams(-1, -2))
        root.addView(left, FrameLayout.LayoutParams(d(820), d(580)).apply { leftMargin = d(96); topMargin = d(320) })

        val right = GlassUi.panel(this, S, 0xFF8FA3C0.toInt())
        val rc = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(d(40), d(36), d(40), d(36)) }
        rc.addView(GlassUi.text(this, S, 22, 0xB3FFFFFF.toInt(), true).apply { text = L("ХОД УСТАНОВКИ", "ХІД ВСТАНОВЛЕННЯ"); letterSpacing = 0.08f })
        logView = GlassUi.text(this, S, 24, 0xEEFFFFFF.toInt()).apply { setLineSpacing(0f, 1.3f)
            text = L("Выбери профиль и нажми «Начать установку». Здесь будет видно, что ставится и настраивается.", "Обери профіль і натисни «Почати встановлення». Тут буде видно, що ставиться і налаштовується.") }
        scroll = ScrollView(this).apply { isFocusable = false; isVerticalScrollBarEnabled = false; addView(logView) }
        rc.addView(scroll, LinearLayout.LayoutParams(-1, -1).apply { topMargin = d(20) })
        right.addView(rc, FrameLayout.LayoutParams(-1, -1))
        root.addView(right, FrameLayout.LayoutParams(d(820), d(820)).apply { leftMargin = d(1004); topMargin = d(80) })
        setContentView(root)
        setProf(profile)
        start.requestFocus()
    }

    private val lines = mutableListOf<String>()
    private fun log(s: String) {
        // download progress replaces its own previous line
        val prog = s.trimStart().let { it.startsWith("скачано") || it.startsWith("завантажено") }
        if (prog && lines.isNotEmpty() && lines.last().trimStart().let { it.startsWith("скачано") || it.startsWith("завантажено") }) lines[lines.size - 1] = s else lines.add(s)
        logView.text = lines.joinToString("\n")
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun go() {
        if (running) return
        running = true; lines.clear(); logView.text = ""
        val prof = profile
        thread {
            try { Installer.run(applicationContext, prof) { s -> ui.post { log(s) } } }
            catch (e: Throwable) { ui.post { log("✗ ${e.message}") } }
            ui.post {
                running = false
                applyAfter()
            }
        }
    }

    /** Spotify has no official APK download: if the stick had none, open its page in Aurora Store. */
    private fun applyAfter() {
        if (!Installer.installed(this, "com.spotify.tv.android") && Installer.installed(this, "com.aurora.store"))
            log(L("Spotify: открой Aurora Store (Магазин) и найди Spotify.", "Spotify: відкрий Aurora Store (Магазин) і знайди Spotify."))
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && running) return true   // do not leave in the middle
        return super.onKeyDown(keyCode, event)
    }
}

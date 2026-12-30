package com.tilecha.glass

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.concurrent.thread

/**
 * «Удалённая помощь»: the owner lets someone set the device up from afar (his own PC).
 *
 * - Off unless a key is given: GlassSetup/help.txt (lines help_topic=..., help_key=...) or GlassSetup/help.png (a QR of
 *   {"t":..,"k":..}) on a USB stick. The QR picture is there because Android 11 lets apps read pictures from a stick, not text.
 * - On for 24 hours from the moment the key is taken, then off by itself; a badge shows it on screen all that time;
 *   the settings item turns it off at once.
 * - The same channel as the phone remote (public MQTT brokers, AES-256-GCM with that key), on its own topic.
 * - Only listed actions: screen text and picture, the assistant's tools (click, key, type, open app...), open a
 *   settings screen or app, install an APK from a link, device info, and with the device's own adb a few named system
 *   settings. No free shell commands: a leaked key must not turn into full control of the system.
 */
object Help {
    // the third one is MQTT over a WebSocket on port 443, for networks that block 8883 (user and password "public")
    private val BROKERS = listOf(Triple("broker.emqx.io", 8883, null), Triple("broker.hivemq.com", 8883, null), Triple("public.cloud.shiftr.io", 443, "public"))
    private const val DAY = 24 * 3600_000L
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var links: List<Mqtt> = emptyList()
    @Volatile private var runningTopic: String? = null
    private val seen = LinkedHashSet<String>()
    private val answers = object : LinkedHashMap<String, String>() { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, String>?) = size > 10 }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE)
    fun until(ctx: Context) = prefs(ctx).getLong("help_until", 0)
    fun active(ctx: Context) = prefs(ctx).getString("help_key", null) != null && System.currentTimeMillis() < until(ctx)
    fun status(): String = links.joinToString("  ") { (if (it.connected) "✓ " else "✗ ") + it.name + " (" + it.received + "/" + it.packets + (if (it.lastIn > 0) " " + (System.currentTimeMillis() - it.lastIn) / 1000 + "с" else "") + ")" + (if (!it.connected && it.lastError.isNotEmpty()) ": " + it.lastError else "") } +
        (if (Fresh.lastDrop.isNotEmpty()) "  · отброшено: " + Fresh.lastDrop else "") + (if (lastWhy.isNotEmpty()) "  · посл: $lastWhy" else "")
    /** A short stable id of this device (ANDROID_ID), so commands can be addressed when one key is on several devices. */
    fun devId(ctx: Context): String = (android.provider.Settings.Secure.getString(ctx.contentResolver, android.provider.Settings.Secure.ANDROID_ID) ?: "x").take(8)
    fun hasKey(ctx: Context) = prefs(ctx).getString("help_key", null) != null

    /** Looks for a key on a stick; a new one turns help on for 24 h. Then starts or stops the channel. Any thread. */
    fun check(ctx: Context) {
        val app = ctx.applicationContext
        thread {
            sync(app)   // the channel first: reading the stick may be slow (or hang on a box without adb)
            try { readUsb(app)?.let { (t, k) ->
                val p = prefs(app)
                // only a new key turns help on. The same stick left in the TV must not: the user turned help off or its day ran out
                // (then it is turned on by hand in the launcher settings)
                if (p.getString("help_topic", null) != t || p.getString("help_key", null) != k) {
                    p.edit().putString("help_topic", t).putString("help_key", k).putLong("help_until", System.currentTimeMillis() + DAY).apply()
                    android.util.Log.i("Glass", "help: key taken from the stick")
                }
            } } catch (e: Exception) { }
            sync(app)
        }
    }
    /** The last 4 characters of the help topic: shows which key this device has. */
    fun keyId(ctx: Context): String = prefs(ctx).getString("help_topic", null)?.takeLast(4) ?: "—"
    fun on(ctx: Context) { prefs(ctx).edit().putLong("help_until", System.currentTimeMillis() + DAY).apply(); sync(ctx) }
    fun off(ctx: Context) { prefs(ctx).edit().putLong("help_until", 0).apply(); sync(ctx) }

    @Synchronized private fun sync(ctx: Context) {
        val app = ctx.applicationContext
        if (!active(app)) {
            if (links.isNotEmpty()) { links.forEach { it.stop() }; links = emptyList(); runningTopic = null }
            ui.post { badge(app, false) }
            return
        }
        val t = prefs(app).getString("help_topic", null) ?: return
        val k = Base64.decode(prefs(app).getString("help_key", "") ?: "", Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        if (runningTopic != t) {
            links.forEach { it.stop() }
            links = BROKERS.map { (h, port, u) -> Mqtt(h, port, "glass/$t", u) { s -> incoming(app, k, s) }.also { m ->
                // a hello on every connect: the PC sees that this device is there and that its messages get out
                m.onConnect = { l -> l.publish(Remote.seal(k, JSONObject().put("from", "tv").put("hello", devId(app)).put("name", Remote.tvName(app)).put("glass", try { app.packageManager.getPackageInfo(app.packageName, 0).versionCode } catch (e: Exception) { 0 }).put("ts", System.currentTimeMillis()))) }
            }.start() }
            runningTopic = t
        }
        ui.post { badge(app, true) }
        // off by itself at the end of the day
        ui.removeCallbacksAndMessages(this)
        ui.postAtTime({ sync(app) }, this, android.os.SystemClock.uptimeMillis() + (until(app) - System.currentTimeMillis()).coerceAtLeast(1000))
    }

    private fun readUsb(ctx: Context): Pair<String, String>? {
        // with the device's own adb the shell reads any file; else the app reads the folder (text up to Android 10, the QR picture always)
        if (Shell.availableWithin(ctx, 4000)) Installer.usbDir(ctx)?.let { d -> parse(Shell.run(ctx, "cat '$d/help.txt' 2>/dev/null").orEmpty())?.let { return it } }
        val dir = Installer.usbDirApp() ?: return null
        try { parse(File(dir, "help.txt").readText())?.let { return it } } catch (e: Exception) { }
        val png = File(dir, "help.png")
        if (png.canRead()) try {
            val b = BitmapFactory.decodeFile(png.path) ?: return null
            val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
            val src = com.google.zxing.RGBLuminanceSource(b.width, b.height, px)
            val txt = com.google.zxing.qrcode.QRCodeReader().decode(com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(src))).text
            val j = JSONObject(txt); if (j.optString("t").isNotEmpty() && j.optString("k").isNotEmpty()) return j.optString("t") to j.optString("k")
        } catch (e: Exception) { }
        return null
    }
    private fun parse(s: String): Pair<String, String>? {
        val m = s.lines().mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }.toMap()
        val t = m["help_topic"]; val k = m["help_key"]
        return if (!t.isNullOrEmpty() && !k.isNullOrEmpty() && t.length >= 16 && k.length >= 40) t to k else null
    }

    @Volatile var lastWhy = ""
    private fun incoming(ctx: Context, key: ByteArray, sealed: String) {
        if (!active(ctx)) { lastWhy = "off"; return }
        val m = Remote.open(key, sealed) ?: run { lastWhy = "чужой ключ"; return }
        if (m.optString("from") != "help") return
        lastWhy = "cmd " + m.optString("cmd")
        // one key may be on several devices: a command with "dev" is only for that one
        m.optString("dev").takeIf { it.isNotEmpty() }?.let { if (it != devId(ctx)) return }
        val id = m.optString("id"); val ts = m.optLong("ts")
        // a TV box without a clock battery may live in another year: then the time check would drop everything
        if (id.isEmpty() || !Fresh.ok(ctx, "help", ts, 300_000) || !synchronized(seen) { seen.add(id) }) { synchronized(answers) { answers[id] }?.let { a -> links.forEach { it.publish(a) } }; lastWhy += " (пропущено)"; return }
        synchronized(seen) { while (seen.size > 300) seen.remove(seen.first()) }
        thread {
            val out = try { handle(ctx, m) } catch (e: Throwable) { JSONObject().put("error", e.toString().take(300)) }
            val reply = Remote.seal(key, out.put("from", "tv").put("re", id).put("ts", System.currentTimeMillis()))
            synchronized(answers) { answers[id] = reply }
            val sent = links.count { it.publish(reply) }
            lastWhy = "ответ " + m.optString("cmd") + " → $sent"
        }
    }

    private fun handle(ctx: Context, m: JSONObject): JSONObject {
        val tools = AgentTools(ctx) { true }
        val sh = Shell.availableWithin(ctx, 4000)
        return when (m.optString("cmd")) {
            "info" -> JSONObject().put("threads", Thread.getAllStackTraces().keys.groupingBy { it.name.replace(Regex("\\d+"), "#") }.eachCount().entries.sortedByDescending { it.value }.take(12).joinToString { "${it.key}=${it.value}" })
                .put("dev", devId(ctx)).put("name", Remote.tvName(ctx)).put("model", "${Build.MANUFACTURER} ${Build.MODEL}").put("device", Build.DEVICE).put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT)
                .put("abi", Build.SUPPORTED_ABIS.joinToString()).put("glass", Updater.current(ctx)).put("time", java.util.Date().toString()).put("clock_wrong", Net.clockWrong())
                .put("adb", sh).put("home_is_glass", Installer.isHome(ctx)).put("access_on", Installer.accessOn(ctx)).put("access_running", GlassAccess.inst != null)
                .put("acc_enabled", android.provider.Settings.Secure.getInt(ctx.contentResolver, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, -1))
                .put("acc_services", android.provider.Settings.Secure.getString(ctx.contentResolver, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES))
                .put("acc_bound", (ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager)
                    .getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK).joinToString { it.id })
                .put("acc_cache", GlassAccess.inst?.cacheWay).put("acc_connects", GlassAccess.connects).put("acc_log", GlassAccess.lifeLog)
                .put("foreground", GlassAccess.inst?.foreground() ?: "").put("free_mb", Installer.freeBytes(ctx) shr 20).put("ram_mb", Installer.ramMb(ctx))
                .put("stock_launchers", JSONArray(GlassAccess.stockLaunchers(ctx).toList())).put("help_until", java.util.Date(until(ctx)).toString())
                .put("dns_github", try { java.net.InetAddress.getByName("github.com").hostAddress } catch (e: Exception) { "FAIL " + e.javaClass.simpleName })
                .put("doh_github", Net.resolve("github.com") ?: "FAIL")
            "dump" -> JSONObject().put("screen", GlassAccess.inst?.dump() ?: "accessibility service is off")
            "shot" -> shot(ctx, m.optInt("w", 960))
            // the assistant's own actions: click, key, type_text, open_app, app_search, open_url, set_volume, seek...
            "tool" -> tools.call(m.optString("name"), m.optJSONObject("args") ?: JSONObject()).also { it.remove("screen") }.let { r ->
                if (m.optBoolean("with_screen")) r.put("screen", GlassAccess.inst?.dump() ?: "") else r }
            "tap" -> {   // x, y: fractions of the screen (0..1), as on a screenshot
                val dm = android.util.DisplayMetrics(); @Suppress("DEPRECATION") (ctx.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.getRealMetrics(dm)
                GlassAccess.inst?.gesture((m.optDouble("x") * dm.widthPixels).toFloat(), (m.optDouble("y") * dm.heightPixels).toFloat(), null, null, if (m.optBoolean("long")) 700 else 60)
                JSONObject().put("result", if (GlassAccess.inst != null) "tapped" else "accessibility service is off")
            }
            "swipe" -> {   // x, y -> x2, y2: fractions of the screen
                val dm = android.util.DisplayMetrics(); @Suppress("DEPRECATION") (ctx.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay.getRealMetrics(dm)
                GlassAccess.inst?.gesture((m.optDouble("x") * dm.widthPixels).toFloat(), (m.optDouble("y") * dm.heightPixels).toFloat(),
                    (m.optDouble("x2") * dm.widthPixels).toFloat(), (m.optDouble("y2") * dm.heightPixels).toFloat(), m.optLong("ms", 300))
                JSONObject().put("result", if (GlassAccess.inst != null) "swiped" else "accessibility service is off")
            }
            // this device must not go to sleep from the remote's power key (an air mouse cannot wake it)
            "nosleep" -> { prefs(ctx).edit().putBoolean("box_nosleep", m.optBoolean("on", true)).apply(); JSONObject().put("result", "box_nosleep=" + m.optBoolean("on", true)) }
            // the assistant, as from the phone remote: test a request end to end (answer + time)
            "ask" -> {
                val lock = Object(); var ans: String? = null; val t0 = System.currentTimeMillis()
                ui.post { AiSession.ask(m.optString("text").take(500), null) { a -> synchronized(lock) { ans = a; lock.notifyAll() } } }
                synchronized(lock) { val until = System.currentTimeMillis() + 240_000; while (ans == null && System.currentTimeMillis() < until) lock.wait(5000) }
                JSONObject().put("answer", ans ?: "…").put("ms", System.currentTimeMillis() - t0)
            }
            // how good this device's internet is: connection times to fixed addresses, and the link counters
            "net" -> {
                val r = JSONArray()
                for ((h, port) in listOf("1.1.1.1" to 443, "8.8.8.8" to 443, "140.82.121.4" to 443)) repeat(5) {
                    val t = System.currentTimeMillis()
                    r.put(try { java.net.Socket().use { it.connect(java.net.InetSocketAddress(h, port), 5000) }; "$h ${System.currentTimeMillis() - t}" } catch (e: Exception) { "$h FAIL ${e.javaClass.simpleName} ${System.currentTimeMillis() - t}" })
                }
                val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                val nets = cm.allNetworks.joinToString { n -> cm.getNetworkCapabilities(n).toString().take(160) }
                val t = System.currentTimeMillis(); val a = Shell.available(ctx)
                JSONObject().put("tcp_ms", r).put("nets", nets).put("links", status()).put("shell", "$a ${System.currentTimeMillis() - t} ms")
                    .put("reconnects", links.joinToString { it.name + "=" + it.sessions + " " + it.lastEnd })
            }
            // one plain link to a broker, pings after growing pauses: shows when exactly answers stop coming
            "nettest" -> {
                val host = m.optString("host", "broker.emqx.io").takeIf { h -> BROKERS.any { it.first == h } } ?: "broker.emqx.io"
                val r = JSONArray(); val t0 = System.currentTimeMillis(); fun at() = System.currentTimeMillis() - t0
                try { java.net.Socket().use { k ->
                    k.connect(java.net.InetSocketAddress(host, 1883), 10000); k.soTimeout = 4000; k.tcpNoDelay = true
                    r.put("connected ${at()} local=${k.localAddress.hostAddress}")
                    val o = k.getOutputStream(); val i = k.getInputStream()
                    val id = "glass-nt-" + (0..7).map { "0123456789abcdef".random() }.joinToString("")
                    val body = byteArrayOf(0, 4) + "MQTT".toByteArray() + byteArrayOf(4, 2, 0, 60, 0, id.length.toByte()) + id.toByteArray()
                    o.write(byteArrayOf(0x10, body.size.toByte()) + body); o.flush()
                    val b = ByteArray(64); r.put("connack n=${i.read(b)} ${at()}")
                    for (pause in listOf(0, 1, 1, 2, 3, 5, 8, 8)) {
                        Thread.sleep(pause * 1000L); val s = at(); o.write(byteArrayOf(0xC0.toByte(), 0)); o.flush()
                        r.put("pause ${pause}s ping@$s " + try { "n=${i.read(b)} +${at() - s}ms" } catch (e: java.net.SocketTimeoutException) { "NO ANSWER" })
                    }
                } } catch (e: Throwable) { r.put("${at()} $e") }
                JSONObject().put("test", r)
            }
            // connected input devices (remote, air mouse dongle): name, sources, enabled
            "inputs" -> {
                val im = ctx.getSystemService(Context.INPUT_SERVICE) as android.hardware.input.InputManager
                val arr = org.json.JSONArray()
                for (id in im.inputDeviceIds) { val d = im.getInputDevice(id) ?: continue
                    val src = d.sources; val kinds = mutableListOf<String>()
                    if (src and android.view.InputDevice.SOURCE_MOUSE == android.view.InputDevice.SOURCE_MOUSE) kinds += "mouse"
                    if (src and android.view.InputDevice.SOURCE_KEYBOARD == android.view.InputDevice.SOURCE_KEYBOARD) kinds += "keys"
                    if (src and android.view.InputDevice.SOURCE_DPAD == android.view.InputDevice.SOURCE_DPAD) kinds += "dpad"
                    arr.put("${d.name} [${kinds.joinToString(",")}] vid=${d.vendorId} pid=${d.productId}") }
                val au = org.json.JSONArray()
                if (android.os.Build.VERSION.SDK_INT >= 23) { val am = ctx.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager
                    for (d in am.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS)) au.put("${d.productName} type=${d.type} id=${d.id}") }
                JSONObject().put("inputs", arr).put("audio_in", au)
            }
            "scroll" -> JSONObject().put("result", GlassAccess.inst?.scroll(m.optInt("n", 1)) ?: "accessibility service is off")   // n > 0 down, < 0 up
            "intent" -> {
                val i = Intent()
                m.optString("action").takeIf { it.isNotEmpty() }?.let { i.action = it }
                m.optString("pkg").takeIf { it.isNotEmpty() }?.let { p -> m.optString("cls").takeIf { it.isNotEmpty() }?.let { i.setClassName(p, it) } ?: i.setPackage(p) }
                m.optString("data").takeIf { it.isNotEmpty() }?.let { i.data = android.net.Uri.parse(it) }
                m.optJSONObject("extras")?.let { e -> e.keys().forEach { k -> i.putExtra(k, e.optString(k)) } }
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try { ctx.startActivity(i); JSONObject().put("result", "started") } catch (e: Exception) { JSONObject().put("error", e.toString().take(200)) }
            }
            "packages" -> JSONObject().put("packages", JSONArray(ctx.packageManager.getInstalledPackages(0).map { pi ->
                val ai = pi.applicationInfo
                "${pi.packageName}|${pi.versionName}|" + (if (ai != null && ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0) "sys" else "user") + "|" + (if (ai?.enabled == true) "on" else "off")
            }.sorted()))
            "install" -> {
                // a link to an APK (any https; through Net, so a broken DNS does not matter); the system install window asks the user unless adb is there
                val f = File(ctx.cacheDir, "help.apk")
                val c = Net.follow(m.optString("url"), 15000, 30000)
                if (c.responseCode !in 200..299) return JSONObject().put("error", "HTTP ${c.responseCode}")
                c.inputStream.use { i -> f.outputStream().use { i.copyTo(it) } }
                JSONObject().put("result", Pkg.installAny(ctx, listOf(f)) ?: "installed").also { f.delete() }
            }
            // Glass's own log lines (an app reads only its own process log) and the mic trace
            "logcat" -> JSONObject().put("log", try { Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "time", "-t", m.optInt("n", 300).coerceIn(20, 2000).toString()))
                .inputStream.bufferedReader().readText().lines().filter { l -> m.optString("grep").let { it.isEmpty() || l.contains(it, true) } }.joinToString("\n").takeLast(12000) } catch (e: Exception) { e.toString() })
                .put("mic_trace", try { File(ctx.filesDir, "mic_trace.txt").readText().takeLast(3000) } catch (e: Exception) { "" })
            "tvlog" -> JSONObject().put("log", try { File(ctx.filesDir, "tv_log.txt").readText().takeLast(6000) } catch (e: Exception) { "no channel log" })
            "log" -> JSONObject().put("log", try { File(ctx.filesDir, "setup_log.txt").readText().takeLast(6000) } catch (e: Exception) { "no installer log" })
                .put("crash", try { File(crashDir(ctx), "crash.txt").readText().takeLast(12000) } catch (e: Exception) { "no crashes" })
            // the name the phone remote shows (and the system device name when adb is there)
            "name" -> { val n = m.optString("name").filter { it.isLetterOrDigit() || it == ' ' || it == '-' }.trim().take(30)
                if (n.isEmpty()) JSONObject().put("error", "empty") else {
                    prefs(ctx).edit().putString("rc_name", n).apply()
                    if (sh) Shell.run(ctx, "settings put global device_name '$n'; settings put secure bluetooth_name '$n'; settings put global wifi_p2p_device_name '$n'")
                    JSONObject().put("result", "name $n" + if (sh) " (system too)" else "")
                } }
            "help_off" -> { off(ctx); JSONObject().put("result", "help is off") }
            // named system changes, only with the device's own adb (as the installer does them)
            "sys" -> if (!sh) JSONObject().put("error", "no adb on this device") else sys(ctx, m)
            else -> JSONObject().put("error", "unknown command")
        }
    }

    private val SETTINGS_OK = setOf("global:private_dns_mode", "global:private_dns_specifier", "global:auto_time", "global:auto_time_zone", "global:ntp_server",
        "global:window_animation_scale", "global:transition_animation_scale", "global:animator_duration_scale", "global:stay_on_while_plugged_in",
        "system:screen_off_timeout", "secure:screensaver_enabled", "secure:sleep_timeout", "secure:location_mode", "global:wifi_scan_always_enabled")
    private fun sys(ctx: Context, m: JSONObject): JSONObject {
        val pkg = m.optString("pkg").filter { it.isLetterOrDigit() || it == '.' || it == '_' }
        return when (m.optString("op")) {
            "set_home" -> JSONObject().put("result", Shell.run(ctx, "cmd package set-home-activity ${ctx.packageName}/.MainActivity").orEmpty())
            "disable" -> if (pkg.isEmpty() || Installer.isProtected(pkg)) JSONObject().put("error", "protected or empty") else
                JSONObject().put("result", Shell.run(ctx, "pm disable-user --user 0 $pkg").orEmpty()).also { KeepOff.add(ctx, listOf(pkg)) }
            "enable" -> JSONObject().put("result", Shell.run(ctx, "pm enable $pkg").orEmpty()).also { KeepOff.remove(ctx, setOf(pkg)) }
            "settings" -> {
                val ns = m.optString("ns"); val k = m.optString("key"); val v = m.optString("value")
                if ("$ns:$k" !in SETTINGS_OK || v.any { it == ';' || it == '&' || it == '|' || it == '`' || it == '$' || it == '\'' || it == '"' || it == ' ' })
                    JSONObject().put("error", "not allowed")
                else JSONObject().put("result", Shell.run(ctx, if (m.has("value")) "settings put $ns $k '$v'; settings get $ns $k" else "settings get $ns $k").orEmpty())
            }
            "grant" -> {
                val perm = m.optString("perm")
                if (perm !in setOf("android.permission.RECORD_AUDIO", "android.permission.WRITE_SECURE_SETTINGS", "android.permission.CHANGE_CONFIGURATION", "android.permission.READ_EXTERNAL_STORAGE"))
                    JSONObject().put("error", "not allowed")
                else JSONObject().put("result", Shell.run(ctx, "pm grant ${ctx.packageName} $perm 2>&1").orEmpty().ifEmpty { "granted" })
            }
            "access_on" -> {
                val acc = "${ctx.packageName}/${ctx.packageName}.GlassAccess"
                val cur = Shell.run(ctx, "settings get secure enabled_accessibility_services").orEmpty().trim()
                if (acc !in cur) Shell.run(ctx, "settings put secure enabled_accessibility_services " + (if (cur.isEmpty() || cur == "null") acc else "$cur:$acc") + "; settings put secure accessibility_enabled 1")
                JSONObject().put("result", Shell.run(ctx, "settings get secure enabled_accessibility_services").orEmpty())
            }
            else -> JSONObject().put("error", "unknown op")
        }
    }

    /** The screen as JPEG: accessibility screenshot (Android 11+), else the device's adb, else only the text dump. */
    private fun shot(ctx: Context, w: Int): JSONObject {
        var bmp: Bitmap? = null
        GlassAccess.inst?.let { a ->
            val l = java.util.concurrent.CountDownLatch(1)
            ui.post { a.screenshot { b -> bmp = b; l.countDown() } }
            l.await(6, java.util.concurrent.TimeUnit.SECONDS)
        }
        if (bmp == null && Shell.availableWithin(ctx, 4000)) {
            val b64 = Shell.run(ctx, "screencap -p | base64 -w 0 2>/dev/null || screencap -p | base64").orEmpty().replace("\n", "")
            if (b64.length > 100) try { val raw = Base64.decode(b64, Base64.DEFAULT); bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size) } catch (e: Exception) { }
        }
        val b = bmp ?: return JSONObject().put("error", "no screenshot on this device").put("screen", GlassAccess.inst?.dump() ?: "")
        val sw = w.coerceIn(320, 1280); val s = Bitmap.createScaledBitmap(b, sw, (b.height.toLong() * sw / b.width).toInt(), true)
        val o = ByteArrayOutputStream(); s.compress(Bitmap.CompressFormat.JPEG, 60, o)
        return JSONObject().put("jpeg", Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP)).put("w", s.width).put("h", s.height)
    }

    // ---- the badge: on screen the whole time help is on ----
    private var badgeView: android.view.View? = null
    private fun badge(ctx: Context, show: Boolean) {
        val a = GlassAccess.inst ?: return
        val wm = a.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        badgeView?.let { try { wm.removeView(it) } catch (e: Exception) { } }; badgeView = null
        if (!show) return
        val t = android.widget.TextView(a).apply {
            text = AiSession.L("Удалённая помощь включена до ", "Віддалена допомога увімкнена до ") + java.text.SimpleDateFormat("dd.MM HH:mm").format(java.util.Date(until(ctx)))
            setTextColor(0xFFFFFFFF.toInt()); textSize = 13f; setPadding(18, 8, 18, 8)
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = 40f; setColor(0xCCB3261E.toInt()) }
        }
        val lp = android.view.WindowManager.LayoutParams(-2, -2, android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, android.graphics.PixelFormat.TRANSLUCENT)
        lp.gravity = android.view.Gravity.TOP or android.view.Gravity.END; lp.x = 16; lp.y = 12
        try { wm.addView(t, lp); badgeView = t } catch (e: Exception) { }
    }
}

/** A stick was plugged in: maybe it carries a help key. */
class UsbReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) { Help.check(ctx) }
}

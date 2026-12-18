package com.tilecha.glass

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * Control from the phone (the Glass mini app in Telegram, or the same page in a browser).
 *
 * No open port on the TV and no server of ours: the TV subscribes to a random topic on ntfy.sh (a public
 * message relay) and the phone posts there. Every message is AES-256-GCM encrypted with a key that only the
 * TV and the paired phones know (it travels once, in the QR code on the TV screen), carries a timestamp and an id,
 * and anything that does not decrypt, is older than two minutes or was seen before is dropped.
 * Off by default; the settings turn it on and show the QR code. "Новый ключ" cuts off every paired phone.
 */
object Remote {
    const val PAGE = "https://tilecha.github.io/glass-tv-launcher/remote/"
    private const val RELAY = "https://ntfy.sh/"
    /** Main channel: public MQTT brokers, both at once (no daily quota); ntfy stays for pages of older versions. */
    // the third one is MQTT over a WebSocket on port 443, for networks that block 8883 (user and password "public")
    private val BROKERS = listOf(Triple("broker.emqx.io", 8883, null), Triple("broker.hivemq.com", 8883, null), Triple("public.cloud.shiftr.io", 443, "public"))
    @Volatile private var links: List<Mqtt> = emptyList()
    /** Voice from the phone comes in pieces (a broker message should stay small): voice id -> pieces. */
    private val parts = HashMap<String, Array<ByteArray?>>()
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var gen = 0
    private val seen = LinkedHashSet<String>()
    /** The last answers by command id: the phone repeats a command until answered, and the answer itself may have been lost. */
    private val answers = object : LinkedHashMap<String, String>() { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, String>?) = size > 30 }
    private val rnd = SecureRandom()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = prefs(ctx).getBoolean("rc_on", false)

    /** Topic + key, made once (or again by [newKey]). */
    private fun creds(ctx: Context): Pair<String, ByteArray> {
        val p = prefs(ctx)
        var t = p.getString("rc_topic", null); var k = p.getString("rc_key", null)
        if (t == null || k == null) {
            t = "glass-" + ByteArray(12).also { rnd.nextBytes(it) }.joinToString("") { "%02x".format(it) }
            k = Base64.encodeToString(ByteArray(32).also { rnd.nextBytes(it) }, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING)
            p.edit().putString("rc_topic", t).putString("rc_key", k).apply()
        }
        return t to Base64.decode(k, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }
    fun newKey(ctx: Context) { prefs(ctx).edit().remove("rc_topic").remove("rc_key").apply(); restart(ctx) }
    fun tvName(ctx: Context) = prefs(ctx).getString("rc_name", null) ?: (android.os.Build.MODEL ?: "TV")

    /** What the QR code holds: the page with the pairing data after "#" (never sent to any server by the browser). */
    fun pairLink(ctx: Context): String {
        val (t, k) = creds(ctx)
        val payload = JSONObject().put("t", t).put("k", Base64.encodeToString(k, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)).put("n", tvName(ctx))
        return PAGE + "#p=" + Base64.encodeToString(payload.toString().toByteArray(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }
    fun qr(text: String, size: Int): Bitmap {
        val m = com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, size, size, mapOf(com.google.zxing.EncodeHintType.MARGIN to 1))
        val px = IntArray(size * size) { i -> if (m[i % size, i / size]) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }

    // ---------- crypto: base64url(iv 12 bytes + AES-GCM ciphertext) ----------
    // The plaintext is JSON, or raw-deflated JSON for big messages (an SDP): the relay takes at most 4 KB per message.
    private fun encrypt(key: ByteArray, plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return iv + c.doFinal(plain)
    }
    private fun decrypt(key: ByteArray, b: ByteArray): ByteArray? = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, b, 0, 12))
        c.doFinal(b, 12, b.size - 12)
    } catch (e: Exception) { null }
    internal fun seal(key: ByteArray, o: JSONObject): String {
        var plain = o.toString().toByteArray()
        if (plain.size > 1200) {
            val d = java.util.zip.Deflater(9, true); d.setInput(plain); d.finish()
            val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(4096); while (!d.finished()) out.write(buf, 0, d.deflate(buf)); d.end()
            plain = out.toByteArray()
        }
        return Base64.encodeToString(encrypt(key, plain), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }
    internal fun open(key: ByteArray, s: String): JSONObject? = try {
        var p = decrypt(key, Base64.decode(s.trim(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))!!
        if (p.isNotEmpty() && p[0] != '{'.code.toByte()) {
            val inf = java.util.zip.Inflater(true); inf.setInput(p)
            val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(8192)
            while (!inf.finished()) { val n = inf.inflate(buf); if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break; out.write(buf, 0, n); if (out.size() > 200_000) break }
            inf.end(); p = out.toByteArray()
        }
        JSONObject(String(p))
    } catch (e: Exception) { null }
    /** A file sent with a message (voice from the phone): encrypted bytes, max 4 MB. */
    private fun attachment(key: ByteArray, url: String): ByteArray? = try {
        if (!url.startsWith(RELAY + "file/")) null else {
            val c = URL(url).openConnection() as HttpURLConnection; c.connectTimeout = 10000; c.readTimeout = 20000
            val b = c.inputStream.use { inp -> val o = java.io.ByteArrayOutputStream(); val buf = ByteArray(16384); var n = 0
                while (true) { val r = inp.read(buf); if (r < 0) break; o.write(buf, 0, r); n += r; if (n > 4_000_000) break }; o.toByteArray() }
            decrypt(key, b)
        }
    } catch (e: Exception) { null }

    fun start(ctx: Context) {
        if (!enabled(ctx) || running) return
        running = true
        val my = ++gen
        val app = ctx.applicationContext
        val (t0, k0) = creds(app)
        links.forEach { it.stop() }
        links = BROKERS.map { (h, port, u) -> Mqtt(h, port, "glass/$t0", u) { s -> if (my == gen) incoming(app, t0, k0, s, null, "mqtt") }.start() }
        thread(name = "glass-remote") {
            while (enabled(app) && my == gen) {
                val (topic, key) = creds(app)
                try {
                    val c = URL("$RELAY$topic/json?since=30s").openConnection() as HttpURLConnection
                    c.connectTimeout = 15000; c.readTimeout = 90000   // ntfy sends a keepalive every 45 s
                    c.inputStream.bufferedReader().use { r ->
                        while (my == gen) {
                            val line = r.readLine() ?: break
                            val ev = try { JSONObject(line) } catch (e: Exception) { continue }
                            if (ev.optString("event") != "message") continue
                            incoming(app, topic, key, ev.optString("message"), ev.optJSONObject("attachment")?.optString("url")?.takeIf { it.isNotEmpty() }, "ntfy")
                        }
                    }
                } catch (e: Exception) { android.util.Log.i("Glass", "remote: ${e.message}") }
                if (my == gen) Thread.sleep(5000)
            }
            if (my == gen) running = false
        }
    }
    /** One sealed message from either channel: checked (key, age, seen before) and handled on its own thread. */
    private fun incoming(app: Context, topic: String, key: ByteArray, sealed: String, att: String?, via: String) {
        val m = open(key, sealed) ?: return
        if (m.optString("from") != "app") return
        val id = m.optString("id"); val ts = m.optLong("ts")
        if (id.isEmpty() || !Fresh.ok(app, "rc", ts, 120_000)) return
        if (!synchronized(seen) { seen.add(id) }) {
            // every broker brings its own copy at once; a copy seconds after the answer = the phone did not get it
            if (via == "mqtt") synchronized(answers) { answers[id] }?.let { a -> links.forEach { it.publish(a) } }
            return
        }
        synchronized(seen) { while (seen.size > 400) seen.remove(seen.first()) }
        if (att != null) m.put("_att", att)
        m.put("_via", via)
        if (m.optString("cmd") == "voice_part") { part(m); return }
        thread { handle(app, topic, key, m) }
    }
    private fun part(m: JSONObject) {
        val vid = m.optString("vid"); val n = m.optInt("n"); val i = m.optInt("i")
        if (vid.isEmpty() || n !in 1..200 || i !in 0 until n) return
        val d = try { Base64.decode(m.optString("d"), Base64.DEFAULT) } catch (e: Exception) { return }
        synchronized(parts) {
            if (parts.size > 8) parts.clear()
            parts.getOrPut(vid) { arrayOfNulls(n) }.let { if (it.size == n) it[i] = d }
            (parts as Object).notifyAll()
        }
    }
    /** The pieces of a voice message, waiting a little for late ones. */
    private fun voiceFrom(vid: String): ByteArray? {
        val until = System.currentTimeMillis() + 10_000
        synchronized(parts) {
            while (true) {
                val a = parts[vid]
                if (a != null && a.all { it != null }) { parts.remove(vid); return a.fold(ByteArray(0)) { acc, b -> acc + b!! } }
                val left = until - System.currentTimeMillis(); if (left <= 0) { parts.remove(vid); return null }
                (parts as Object).wait(left)
            }
        }
    }

    /** Link state in words for the settings screen. */
    fun status(): String = links.joinToString("  ") { (if (it.connected) "✓ " else "✗ ") + it.name + (if (it.received > 0) " (${it.received})" else "") + (if (!it.connected && it.lastError.isNotEmpty()) ": " + it.lastError else "") }
    fun stop() { gen++; running = false; links.forEach { it.stop() }; links = emptyList() }
    fun restart(ctx: Context) { stop(); start(ctx) }

    private fun reply(topic: String, key: ByteArray, re: String, data: JSONObject, via: String = "ntfy") {
        if (via == "mqtt") {
            val sealed = seal(key, data.put("from", "tv").put("re", re).put("ts", System.currentTimeMillis()))
            synchronized(answers) { answers[re] = sealed }
            if (links.count { it.publish(sealed) } > 0) return
        }
        try {
            val c = URL("$RELAY$topic").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10000; c.readTimeout = 10000
            c.outputStream.use { it.write(seal(key, data.put("from", "tv").put("re", re).put("ts", System.currentTimeMillis())).toByteArray()) }
            c.inputStream.close()
        } catch (e: Exception) { android.util.Log.i("Glass", "remote reply: ${e.message}") }
    }

    /** Speech-like sound: loud enough and not one steady tone (a beep or hum has almost the same level in every 20 ms). */
    private fun speechIn(wav: ByteArray): Boolean {
        if (wav.size < 44 + 16000) return false
        val n = (wav.size - 44) / 2; val win = 320; val levels = ArrayList<Double>()
        var i = 0
        while (i + win <= n) { var e = 0.0; for (j in 0 until win) { val o = 44 + (i + j) * 2; val v = ((wav[o + 1].toInt() shl 8) or (wav[o].toInt() and 0xFF)).toShort().toDouble(); e += v * v }; levels += Math.sqrt(e / win); i += win }
        if (levels.isEmpty()) return false
        val sorted = levels.sorted(); val loud = sorted[(sorted.size * 0.9).toInt().coerceAtMost(sorted.size - 1)]; val quiet = sorted[(sorted.size * 0.2).toInt()]
        if (!(loud > 300 && loud > quiet * 2.5)) return false
        // a beep keeps the same pitch: in loud windows its zero-crossing rate hardly changes, in speech it jumps around
        val zcr = ArrayList<Double>(); i = 0; var k = 0
        while (i + win <= n) {
            if (levels[k] >= loud * 0.5) { var z = 0; var prev = 0
                for (j in 0 until win) { val o = 44 + (i + j) * 2; val v = ((wav[o + 1].toInt() shl 8) or (wav[o].toInt() and 0xFF)).toShort().toInt(); if ((v >= 0) != (prev >= 0)) z++; prev = v }
                zcr += z.toDouble() }
            i += win; k++
        }
        if (zcr.size < 5) return true
        val mean = zcr.average(); val sd = Math.sqrt(zcr.sumOf { (it - mean) * (it - mean) } / zcr.size)
        return mean > 0 && sd / mean > 0.12
    }

    private fun handle(ctx: Context, topic: String, key: ByteArray, m: JSONObject) {
        val id = m.optString("id")
        val tools = AgentTools(ctx) { true }
        val out: JSONObject = try {
            when (m.optString("cmd")) {
                "ping" -> JSONObject().put("name", tvName(ctx)).put("app", GlassAccess.inst?.foreground() ?: "").put("ver", Updater.current(ctx))
                    .put("screen_off", Power.softOff).put("cast", true).put("power", true).put("voice", true).put("mqtt", true)
                "power" -> JSONObject().put("result", when (m.optString("state")) { "off" -> Power.off(ctx); "on" -> Power.on(ctx); "standby" -> Power.standby(ctx); else -> if (Power.softOff) "off" else "on" }).put("screen_off", Power.softOff)
                "voice" -> {
                    // the phone recorded 16 kHz WAV and sent it encrypted as a file; transcribe here (the keys live on the TV)
                    val wav = (m.optString("vid").takeIf { it.isNotEmpty() }?.let { voiceFrom(it) } ?: m.optString("_att").takeIf { it.isNotEmpty() }?.let { attachment(key, it) })
                        ?: return reply(topic, key, id, JSONObject().put("error", "no audio"), m.optString("_via"))
                    val p = AiSession.prefs(); val k = p.getString("gemini_key", "")?.trim().orEmpty()
                    // no name hints here: with them a noise or a beep came out as "SmartTube" and was obeyed; the phone mic is clear enough without
                    val heard = if (!speechIn(wav)) "" else try { Gemini.transcribe(p, k, wav, "") } catch (e: Exception) { "" }.trim()
                    if (heard.isEmpty()) JSONObject().put("heard", "").put("error", AiSession.L("Не расслышал", "Не розчув"))
                    else if (m.optString("mode") == "type") tools.call("type_text", JSONObject().put("text", heard).put("submit", m.optBoolean("submit"))).put("heard", heard)
                    else {
                        val lock = Object(); var ans: String? = null
                        ui.post { AiSession.ask(heard.take(500), null) { a -> synchronized(lock) { ans = a; lock.notifyAll() } } }
                        synchronized(lock) { val until = System.currentTimeMillis() + 240_000; while (ans == null && System.currentTimeMillis() < until) lock.wait(5000) }
                        JSONObject().put("heard", heard).put("answer", ans ?: "…")
                    }
                }
                "cast" -> {
                    val lock = Object(); var ans: String? = null; var done = false
                    Cast.start(ctx, m.optString("sdp")) { a -> synchronized(lock) { ans = a; done = true; lock.notifyAll() } }
                    synchronized(lock) { val until = System.currentTimeMillis() + 45_000; while (!done && System.currentTimeMillis() < until) lock.wait(1000) }
                    if (ans != null) JSONObject().put("sdp", ans) else JSONObject().put("error", AiSession.L("Не удалось начать трансляцию: разреши запись экрана на телевизоре", "Не вдалося почати трансляцію: дозволь запис екрана на телевізорі"))
                }
                "cast_stop" -> { Cast.stop(); JSONObject().put("result", "stopped") }
                "ask" -> {
                    // the same assistant as the remote's mic: it may open apps, play, change settings; the answer goes back
                    val lock = Object(); var ans: String? = null
                    ui.post { AiSession.ask(m.optString("text").take(500), null) { a -> synchronized(lock) { ans = a; lock.notifyAll() } } }
                    synchronized(lock) { val until = System.currentTimeMillis() + 240_000; while (ans == null && System.currentTimeMillis() < until) lock.wait(5000) }
                    JSONObject().put("answer", ans ?: "…")
                }
                "key" -> tools.call("key", JSONObject().put("name", m.optString("name")).put("quick", true))
                "type" -> tools.call("type_text", JSONObject().put("text", m.optString("text").take(300)).put("submit", m.optBoolean("submit")))
                "apps" -> JSONObject().put("apps", JSONArray().apply {
                    val pm = ctx.packageManager
                    val list = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0) +
                        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                    list.distinctBy { it.activityInfo.packageName }.filter { it.activityInfo.packageName != ctx.packageName }
                        .sortedBy { it.loadLabel(pm).toString().lowercase() }
                        .forEach { put(JSONObject().put("label", it.loadLabel(pm).toString()).put("pkg", it.activityInfo.packageName)) }
                })
                "open" -> tools.call("open_app", JSONObject().put("package", m.optString("pkg")))
                "home" -> tools.call("key", JSONObject().put("name", "home"))
                else -> JSONObject().put("error", "unknown command")
            }
        } catch (e: Exception) { JSONObject().put("error", e.message ?: "error") }
        out.remove("screen")   // the screen dump is for the assistant, not for the phone
        reply(topic, key, id, out, m.optString("_via"))
    }
}

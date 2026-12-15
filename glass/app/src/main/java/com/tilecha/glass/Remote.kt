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
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var gen = 0
    private val seen = LinkedHashSet<String>()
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
    private fun seal(key: ByteArray, o: JSONObject): String {
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return Base64.encodeToString(iv + c.doFinal(o.toString().toByteArray()), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }
    private fun open(key: ByteArray, s: String): JSONObject? = try {
        val b = Base64.decode(s.trim(), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val c = Cipher.getInstance("AES/GCM/NoPadding"); c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, b, 0, 12))
        JSONObject(String(c.doFinal(b, 12, b.size - 12)))
    } catch (e: Exception) { null }

    fun start(ctx: Context) {
        if (!enabled(ctx) || running) return
        running = true
        val my = ++gen
        val app = ctx.applicationContext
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
                            val m = open(key, ev.optString("message")) ?: continue
                            if (m.optString("from") != "app") continue
                            val id = m.optString("id"); val ts = m.optLong("ts")
                            if (id.isEmpty() || Math.abs(System.currentTimeMillis() - ts) > 120_000 || !synchronized(seen) { seen.add(id) }) continue
                            synchronized(seen) { while (seen.size > 200) seen.remove(seen.first()) }
                            thread { handle(app, topic, key, m) }
                        }
                    }
                } catch (e: Exception) { android.util.Log.i("Glass", "remote: ${e.message}") }
                if (my == gen) Thread.sleep(5000)
            }
            if (my == gen) running = false
        }
    }
    fun stop() { gen++; running = false }
    fun restart(ctx: Context) { stop(); start(ctx) }

    private fun reply(topic: String, key: ByteArray, re: String, data: JSONObject) {
        try {
            val c = URL("$RELAY$topic").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10000; c.readTimeout = 10000
            c.outputStream.use { it.write(seal(key, data.put("from", "tv").put("re", re).put("ts", System.currentTimeMillis())).toByteArray()) }
            c.inputStream.close()
        } catch (e: Exception) { android.util.Log.i("Glass", "remote reply: ${e.message}") }
    }

    private fun handle(ctx: Context, topic: String, key: ByteArray, m: JSONObject) {
        val id = m.optString("id")
        val tools = AgentTools(ctx) { true }
        val out: JSONObject = try {
            when (m.optString("cmd")) {
                "ping" -> JSONObject().put("name", tvName(ctx)).put("app", GlassAccess.inst?.foreground() ?: "").put("ver", Updater.current(ctx))
                "ask" -> {
                    // the same assistant as the remote's mic: it may open apps, play, change settings; the answer goes back
                    val lock = Object(); var ans: String? = null
                    ui.post { AiSession.ask(m.optString("text").take(500), null) { a -> synchronized(lock) { ans = a; lock.notifyAll() } } }
                    synchronized(lock) { val until = System.currentTimeMillis() + 240_000; while (ans == null && System.currentTimeMillis() < until) lock.wait(5000) }
                    JSONObject().put("answer", ans ?: "…")
                }
                "key" -> tools.call("key", JSONObject().put("name", m.optString("name")))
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
        reply(topic, key, id, out)
    }
}

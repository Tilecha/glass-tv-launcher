package com.tilecha.glass

import android.content.Context
import android.content.SharedPreferences
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.text.InputType
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Gemini API over plain HTTPS. On the free tier the full "flash" models queue for 40+ s,
 * so everything goes to the "lite" models first (about 1 s); full models are only a fallback.
 */
object Gemini {
    private const val BASE = "https://generativelanguage.googleapis.com/v1beta"
    class Turn(val user: Boolean, val text: String)

    /** Chat models of this key: lite ones first (fast), newest first (each has its own free daily quota). */
    private fun chatModels(p: SharedPreferences, key: String): List<String> {
        p.getString("ai_chat_all", null)?.let { if (System.currentTimeMillis() - p.getLong("ai_model_t", 0) < 86_400_000L && it.isNotEmpty()) return it.split(",") }
        return try {
            val arr = JSONObject(get("$BASE/models?pageSize=200&key=$key")).optJSONArray("models") ?: JSONArray()
            val names = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val m = arr.getJSONObject(i)
                if ("generateContent" in (m.optJSONArray("supportedGenerationMethods")?.toString() ?: "")) names += m.getString("name").removePrefix("models/")
            }
            fun ok(n: String) = "flash" in n && listOf("preview", "exp", "image", "tts", "live", "audio", "embedding", "latest", "omni").none { it in n }
            fun ver(n: String) = Regex("gemini-(\\d+(?:\\.\\d+)?)").find(n)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
            val sorted = names.filter { ok(it) }.sortedWith(compareBy<String>({ if ("lite" in it) 0 else 1 }, { -ver(it) }))
            p.edit().putString("ai_chat_all", sorted.joinToString(",")).putString("ai_model", sorted.firstOrNull()).putLong("ai_model_t", System.currentTimeMillis()).apply()
            sorted
        } catch (e: Exception) { listOf("gemini-3.5-flash-lite", "gemini-3.1-flash-lite") }
    }

    /**
     * generateContent, model by model. Retired models are skipped for the day; slow, overloaded or rate-limited ones
     * only for a while ("skip_$m" = until when). If every model is skipped, a second pass tries them all anyway,
     * so a short network hiccup (e.g. VPN switching) never leaves the assistant with "no model".
     */
    private fun gen(p: SharedPreferences, key: String, body: JSONObject): JSONObject {
        val today = System.currentTimeMillis() / 86_400_000L
        var last: Exception? = null
        val models = chatModels(p, key).filter { p.getLong("dead_$it", -1) != today }
        for (pass in 0..1) for (m in models) {
            val now = System.currentTimeMillis()
            if (pass == 0 && now < p.getLong("skip_$m", 0)) continue
            if (pass == 1 && ("lite" !in m || now >= p.getLong("skip_$m", 0))) continue   // retry skipped lite ones only (fast)
            val b = JSONObject(body.toString())
            if ("lite" !in m) (b.optJSONObject("generationConfig") ?: JSONObject().also { b.put("generationConfig", it) })
                .put("thinkingConfig", JSONObject().put("thinkingLevel", "low"))
            try {
                val t0 = System.currentTimeMillis()
                // pass 0: a lite model gets 7 s (normally ~1 s); slower means its free queue is full, another model is faster
                val r = JSONObject(post("$BASE/models/$m:generateContent?key=$key", b.toString(), if (pass == 0 && "lite" in m) 7000 else if ("lite" in m) 12000 else 15000))
                val ms = System.currentTimeMillis() - t0
                android.util.Log.i("GlassAI", "$m $ms ms, in ${b.toString().length} chars")
                val e = p.edit().putString("ai_model", m).remove("skip_$m")
                // answered, but slowly: the next steps go to another model for 5 min (a film takes 10-20 steps)
                if (ms > 4000 && models.any { it != m && System.currentTimeMillis() >= p.getLong("skip_$it", 0) }) e.putLong("skip_$m", now + 5 * 60_000L)
                e.apply(); return r
            } catch (e: java.net.SocketTimeoutException) {
                android.util.Log.w("GlassAI", "$m timed out, skipping it for 10 min")
                last = e; p.edit().putLong("skip_$m", now + 10 * 60_000L).apply()
            } catch (e: java.io.IOException) {
                android.util.Log.w("GlassAI", "$m network: ${e.message}"); last = e   // network, not the model: no penalty
            } catch (e: Exception) {
                last = e; val msg = e.message ?: ""
                android.util.Log.w("GlassAI", "$m: ${msg.take(160)}")
                when {
                    "HTTP 404" in msg || "no longer available" in msg || "hinking" in msg -> p.edit().putLong("dead_$m", today).apply()
                    "HTTP 429" in msg && ("PerDay" in msg || "per day" in msg.lowercase()) -> p.edit().putLong("dead_$m", today).apply()
                    "HTTP 429" in msg || "HTTP 503" in msg || "HTTP 500" in msg -> {
                        val sec = Regex("retry in ([\\d.]+)s").find(msg)?.groupValues?.get(1)?.toDoubleOrNull()?.toLong() ?: 60L
                        p.edit().putLong("skip_$m", now + sec.coerceIn(20, 600) * 1000).apply()
                    }
                    else -> throw e
                }
            }
        }
        throw last ?: RuntimeException("no model")
    }

    private fun parts(r: JSONObject) = r.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
    private fun text(r: JSONObject): String {
        val ps = parts(r) ?: return ""
        val sb = StringBuilder(); for (i in 0 until ps.length()) { val o = ps.getJSONObject(i); if (!o.optBoolean("thought")) sb.append(o.optString("text")) }; return sb.toString().trim()
    }

    /** Web search without keys: Bing RSS (news feed for news), DuckDuckGo HTML as a fallback. */
    fun webSearch(q: String, news: Boolean = false): String {
        fun clean(s: String) = android.text.Html.fromHtml(s, 0).toString().replace(Regex("\\s+"), " ").trim()
        val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124 Safari/537.36"
        fun fetch(u: String): String {
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 6000; c.readTimeout = 8000; c.setRequestProperty("User-Agent", ua); c.setRequestProperty("Accept-Language", "uk,ru;q=0.9,en;q=0.8")
            return c.inputStream.bufferedReader().readText()
        }
        val enc = java.net.URLEncoder.encode(q, "UTF-8")
        // spam guard: safe search on, adult/casino junk dropped, and a result must share a word with the query
        val junk = Regex("porn|порно|xxx|\\bsex|секс|эротик|casino|казино|1win|pin-?up|onlyfans|escort|интим", RegexOption.IGNORE_CASE)
        val stems = q.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 4 }.map { it.take(5) }
        fun relevant(t: String) = !junk.containsMatchIn(t) && (stems.isEmpty() || stems.any { t.lowercase().contains(it) })
        for (u in listOfNotNull(if (news) "https://www.bing.com/news/search?format=rss&adlt=strict&q=$enc" else null, "https://www.bing.com/search?format=rss&count=10&adlt=strict&q=$enc")) try {
            val x = fetch(u)
            val links = mutableListOf<String>()
            val items = Regex("<item>(.*?)</item>", RegexOption.DOT_MATCHES_ALL).findAll(x).map { it.groupValues[1] }.map { it2 ->
                fun tag(n: String) = Regex("<$n>(.*?)</$n>", RegexOption.DOT_MATCHES_ALL).find(it2)?.groupValues?.get(1) ?: ""
                val date = tag("pubDate").let { if (it.isNotEmpty()) " [$it]" else "" }
                val link = clean(tag("link"))
                val line = clean(tag("title")) + date + " (" + link + "): " + clean(tag("description"))
                if (relevant(line) && link.startsWith("http")) links += link
                line
            }.filter { it.length > 10 && relevant(it) }.take(7).toList()
            if (items.isNotEmpty()) {
                // snippets rarely hold the actual numbers: add the text of the top pages (fetched in parallel)
                val pages = links.take(3).map { l -> java.util.concurrent.Executors.newSingleThreadExecutor().let { ex -> val f = ex.submit<String> { pageText(l, q, 1400) }; ex.shutdown(); l to f } }
                    .mapNotNull { (l, f) -> try { f.get(7, java.util.concurrent.TimeUnit.SECONDS).takeIf { it.length > 200 }?.let { "PAGE $l:\n$it" } } catch (e: Exception) { null } }
                android.util.Log.i("GlassAI", "search: ${items.size} results, pages ${pages.map { it.length }}")
                return (items + pages).joinToString("\n")
            }
        } catch (e: Exception) { }
        try {
            val h = fetch("https://html.duckduckgo.com/html/?kp=1&q=$enc")
            val sn = Regex("class=\"result__snippet\"[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL).findAll(h).map { clean(it.groupValues[1]) }.filter { relevant(it) }.take(7).toList()
            if (sn.isNotEmpty()) return sn.joinToString("\n")
        } catch (e: Exception) { }
        return ""
    }

    /** Visible text of a web page; with [q], the part around the first words of the query. */
    fun pageText(url: String, q: String?, max: Int): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000; c.readTimeout = 6000; c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124 Safari/537.36")
        c.setRequestProperty("Accept-Language", "uk,ru;q=0.9,en;q=0.8")
        if ((c.contentType ?: "").let { "html" !in it && "text" !in it }) return ""
        val html = c.inputStream.bufferedReader().use { r ->
            val sb = StringBuilder(); val b = CharArray(16384)
            while (sb.length < 800_000) { val n = r.read(b); if (n < 0) break; sb.append(b, 0, n) }
            sb.toString()
        }
        val body = html.replace(Regex("(?is)<(script|style|noscript|svg|head|nav|footer)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?s)<[^>]+>"), " ")
        val t = android.text.Html.fromHtml(body, 0).toString().replace(Regex("\\s+"), " ").trim()
        if (q == null) return t.take(max)
        val words = q.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 3 }
        val low = t.lowercase()
        // the window with most query words and numbers (facts live in tables and figures; menus have neither)
        val keys = words.map { it.take(4) }.distinct()
        val nums = Regex("\\d+[.,]\\d+|\\d{2,}").findAll(t).map { it.range.first }.toList()
        var at = 0; var best = -1.0
        var p = 0
        while (p < t.length) {
            val win = low.substring(p, minOf(low.length, p + max))
            val sc = keys.count { it in win } * 3.0 + nums.count { it in p until p + max }.coerceAtMost(40) * 0.5
            if (sc > best) { best = sc; at = p }
            p += 250
        }
        val from = maxOf(0, at - 50)
        return t.substring(from, minOf(t.length, from + max))
    }

    private fun audioPart(wav: ByteArray) = JSONObject().put("inline_data", JSONObject().put("mime_type", "audio/wav").put("data", Base64.encodeToString(wav, Base64.NO_WRAP)))
    private fun sysPart(s: String) = JSONObject().put("parts", JSONArray().put(JSONObject().put("text", s)))

    /** Speech to text (voice typing in other apps, and the user's bubble in the chat). */
    /** Phrases Whisper is known to invent from YouTube subtitle credits (on pauses and noise); they never belong to a command. */
    private val junk = listOf(
        Regex("(?iu)субтитр\\S*\\s+(сделал|делал|создавал|создал|подготовил|подогнал|делала|сделала|зроби\\S*|створ\\S*|підготу\\S*)\\s*\\S*"),
        Regex("(?iu)(редактор|корректор)\\s+субтитров\\s*\\S*(\\s+\\S\\.\\s*\\S+)?"), Regex("(?iu)корректор\\s+\\S\\.\\s*\\S+"),
        Regex("(?iu)dimatorzok|amara\\.org|субтитры\\s+by\\s+\\S+|subtitles\\s+by\\s+\\S+"),
        Regex("(?iu)продолжение следует\\.*"), Regex("(?iu)(подписывайтесь|подпишись|ставьте лайк)[^.!?]*[.!?]?"),
        Regex("(?iu)^\\s*(спасибо за (просмотр|внимание)|дякую за перегляд|thank(s| you) for watching)[.!]*\\s*$"),
        // the whole text is only one of these: what Whisper says for a hum, a beep or silence
        Regex("(?iu)^\\s*(thank you|thanks|you|bye|okay|спасибо|дякую|угу|ага|м+)[.!]*\\s*$"),
    )
    fun dropJunk(s: String): String {
        var t = s
        for (r in junk) t = r.replace(t, " ")
        t = t.replace(Regex("\\s+"), " ").trim().trim('.', ',', ' ')
        if (t != s.trim()) android.util.Log.i("GlassAI", "dropped subtitle junk: \"$s\" -> \"$t\"")
        return t
    }

    /** Whisper large-v3 on Groq (free key): much better with names and mixed Russian / Ukrainian than the lite models. */
    private fun whisper(groq: String, wav: ByteArray, hints: String, lang: String): String {
        val b = "----glass" + System.nanoTime()
        val out = ByteArrayOutputStream()
        fun field(n: String, v: String) = out.write("--$b\r\nContent-Disposition: form-data; name=\"$n\"\r\n\r\n$v\r\n".toByteArray())
        // language fixed: on room noise Whisper otherwise "hears" random languages (Icelandic, Welsh...)
        field("model", "whisper-large-v3-turbo"); field("response_format", "verbose_json"); field("temperature", "0"); if (lang != "auto") field("language", lang)
        if (hints.isNotBlank()) field("prompt", "Команды телевизору. " + hints.take(600))
        out.write("--$b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.wav\"\r\nContent-Type: audio/wav\r\n\r\n".toByteArray()); out.write(wav); out.write("\r\n--$b--\r\n".toByteArray())
        val c = URL("https://api.groq.com/openai/v1/audio/transcriptions").openConnection() as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 10000; c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Authorization", "Bearer $groq"); c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$b")
        c.outputStream.use { it.write(out.toByteArray()) }
        if (c.responseCode !in 200..299) throw RuntimeException("Groq HTTP ${c.responseCode}: " + (c.errorStream?.bufferedReader()?.readText() ?: "").take(200))
        val j = JSONObject(c.inputStream.bufferedReader().readText())
        // no speech, only noise: Whisper still invents a sentence, its segments then say so
        val segs = j.optJSONArray("segments")
        if (segs != null && segs.length() > 0) {
            var speech = false
            for (i in 0 until segs.length()) { val s = segs.getJSONObject(i); if (s.optDouble("no_speech_prob", 0.0) < 0.9 || s.optDouble("avg_logprob", 0.0) > -0.8) speech = true }   // turbo often reports high no_speech_prob on real speech
            if (!speech) { android.util.Log.i("GlassAI", "whisper: noise only (${j.optString("text").take(60)})"); return "" }
        }
        // auto: only Russian, Ukrainian or English are expected; anything else is a misheard language, so say it again in the main one
        val detected = j.optString("language").lowercase()
        if (lang == "auto" && detected.isNotEmpty() && detected !in setOf("russian", "ukrainian", "english", "ru", "uk", "en")) { android.util.Log.i("GlassAI", "whisper heard $detected, retry ru"); return whisper(groq, wav, hints, "ru") }
        return dropJunk(j.optString("text").trim())
    }

    /** [hints]: words likely to be said (app and channel names), so names come out spelled right. */
    fun transcribe(p: SharedPreferences, key: String, wav: ByteArray, hints: String = ""): String {
        p.getString("groq_key", "")?.trim()?.takeIf { it.isNotEmpty() }?.let { g ->
            try { val t0 = System.currentTimeMillis(); val s = whisper(g, wav, hints, p.getString("speech_lang", "auto") ?: "auto"); android.util.Log.i("GlassAI", "whisper ${System.currentTimeMillis() - t0} ms"); return s }
            catch (e: Exception) { android.util.Log.w("GlassAI", "whisper failed, Gemini instead: ${e.message}") }
        }
        val c = JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(audioPart(wav))))
        val r = gen(p, key, JSONObject().put("contents", c)
            .put("system_instruction", sysPart("Speech recognition for a TV voice assistant. Output only the exact words spoken (Russian, Ukrainian or English), in the original language and script, with normal punctuation, no quotes, no comments. The user talks to a TV: commands like open an app, play something on YouTube, switch a TV channel, turn VPN on, questions. If there is no speech, output nothing." + (if (hints.isNotBlank()) "\nIf one of these names is clearly said, spell it like this: $hints. Never output a name from this list that was not actually said; write unknown words as you hear them." else "")))
            .put("generationConfig", JSONObject().put("temperature", 0).put("maxOutputTokens", 200)))
        return dropJunk(text(r).trim().trim('"', '«', '»').trim())
    }

    /**
     * The assistant: one conversation with function calling. The model decides what to do (search, open an app,
     * operate any app through the screen reader, play, switch channels); [call] runs a function and returns its result.
     */
    fun agent(p: SharedPreferences, key: String, history: List<Turn>, text: String?, wav: ByteArray?, sys: String,
              tools: JSONArray, call: (String, JSONObject) -> JSONObject, alive: () -> Boolean): String {
        val c = JSONArray()
        for (t in history.takeLast(12)) c.put(JSONObject().put("role", if (t.user) "user" else "model").put("parts", JSONArray().put(JSONObject().put("text", t.text))))
        val p1 = JSONArray()
        if (wav != null) p1.put(audioPart(wav))
        if (!text.isNullOrBlank()) p1.put(JSONObject().put("text", text))
        c.put(JSONObject().put("role", "user").put("parts", p1))
        var lastText = ""
        val seen = HashMap<String, Int>(); var outOfRounds = false
        for (step in 0 until 45) {   // operating an app by its screen takes many small steps (search, title, season, episode, voice-over...)
            if (!alive()) return ""
            // the last round has no tools: the model must answer with what it has
            val body = JSONObject().put("contents", c).put("generationConfig", JSONObject().put("temperature", 0.4).put("maxOutputTokens", 900))
            body.put("tools", JSONArray().put(JSONObject().put("functionDeclarations", tools)))
            if (step < 44) body.put("system_instruction", sysPart(sys))
            else body.put("system_instruction", sysPart("$sys\nNo more functions now: answer the user from what you already found."))
                .put("toolConfig", JSONObject().put("functionCallingConfig", JSONObject().put("mode", "NONE")))
            if (step == 44) outOfRounds = true
            val r = gen(p, key, body)
            val content = r.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content") ?: break
            lastText = text(r)
            val ps = content.optJSONArray("parts") ?: JSONArray()
            val calls = (0 until ps.length()).mapNotNull { ps.getJSONObject(it).optJSONObject("functionCall") }
            if (calls.isEmpty()) break
            if (!content.has("role")) content.put("role", "model")
            c.put(content)
            val resp = JSONArray()
            for (fc in calls) {
                val name = fc.optString("name")
                val res = try { call(name, fc.optJSONObject("args") ?: JSONObject()) } catch (e: Exception) { JSONObject().put("error", e.message ?: e.javaClass.simpleName) }
                android.util.Log.i("GlassAI", "tool $name ${fc.optJSONObject("args")} -> ${res.toString().take(300)}")
                // the same action with the same outcome again and again (pressing up on a stuck screen): tell the model to change tactics
                val sig = name + fc.optJSONObject("args") + res.optString("screen").hashCode()
                val times = (seen[sig] ?: 0) + 1; seen[sig] = times   // counts loops too (down, up, down, up...), not only the same key in a row
                if (times >= 3) res.put("note", "You are going in circles. In a season list that does not have the needed season, open the voice-over list and pick another voice-over. This did nothing, the screen is the same as before. Do not repeat it. Try something else: click an item by its text (a dropdown opens a popup list shown on top), key ok on the focused item, scroll the other way, or go back and take another path.")
                val fr = JSONObject().put("name", name).put("response", res)
                if (fc.has("id")) fr.put("id", fc.getString("id"))
                resp.put(JSONObject().put("functionResponse", fr))
            }
            c.put(JSONObject().put("role", "user").put("parts", resp))
        }
        if (lastText.isBlank()) lastText = if (!outOfRounds) "Готово." else when (p.getString("lang", "ru")) {
            "uk" -> "Не вдалося довести до кінця. Подивіться, що на екрані, або скажіть точніше."
            "en" -> "I could not finish this. Check the screen or say it more precisely."
            else -> "Не получилось довести до конца. Посмотри, что на экране, или скажи точнее."
        }
        return lastText.replace("**", "").replace(Regex("\\s?\\[\\d+(,\\s*\\d+)*]"), "").trim()
    }

    /** All TTS models of this key, cheapest/newest first. */
    private fun ttsModels(p: SharedPreferences, key: String): List<String> {
        p.getString("ai_tts_all", null)?.let { if (System.currentTimeMillis() - p.getLong("ai_model_t", 0) < 86_400_000L && it.isNotEmpty()) return it.split(",") }
        return try {
            val arr = JSONObject(get("$BASE/models?pageSize=200&key=$key")).optJSONArray("models") ?: JSONArray()
            val names = (0 until arr.length()).map { arr.getJSONObject(it).getString("name").removePrefix("models/") }.filter { "tts" in it }
            fun ver(n: String) = Regex("gemini-(\\d+(?:\\.\\d+)?)").find(n)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
            fun rank(n: String) = (if ("lite" in n) 0 else if ("flash" in n) 1 else 2)
            val sorted = names.sortedWith(compareBy<String>({ rank(it) }, { -ver(it) }))
            p.edit().putString("ai_tts_all", sorted.joinToString(",")).apply()
            sorted
        } catch (e: Exception) { emptyList() }
    }

    /** Gemini speech: 24 kHz mono 16-bit PCM, or null. */
    fun speak(p: SharedPreferences, key: String, text: String): ByteArray? {
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text.take(900))))))
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("AUDIO"))
                .put("speechConfig", JSONObject().put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", "Kore")))))
        val today = System.currentTimeMillis() / 86_400_000L
        var r: JSONObject? = null
        for (m in ttsModels(p, key)) {
            if (p.getLong("tts_out_$m", -1) == today) continue
            try { r = JSONObject(post("$BASE/models/$m:generateContent?key=$key", body.toString(), 20000)); break }
            catch (e: Exception) { if ("429" in (e.message ?: "") || e is java.net.SocketTimeoutException) p.edit().putLong("tts_out_$m", today).apply() else throw e }
        }
        if (r == null) return null
        val part = parts(r)?.optJSONObject(0)
        val data = part?.optJSONObject("inlineData")?.optString("data") ?: part?.optJSONObject("inline_data")?.optString("data") ?: return null
        val raw = Base64.decode(data, Base64.DEFAULT)
        if (raw.size > 44 && String(raw, 0, 4) == "RIFF") {
            var i = 12
            while (i + 8 <= raw.size) {
                val id = String(raw, i, 4)
                val len = (raw[i + 4].toInt() and 255) or ((raw[i + 5].toInt() and 255) shl 8) or ((raw[i + 6].toInt() and 255) shl 16) or ((raw[i + 7].toInt() and 255) shl 24)
                if (id == "data") return raw.copyOfRange(i + 8, minOf(raw.size, i + 8 + len))
                i += 8 + len
            }
        }
        return raw
    }

    private fun get(u: String): String {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = 15000
        return read(c)
    }
    private fun post(u: String, body: String, timeout: Int): String {
        val c = URL(u).openConnection() as HttpURLConnection
        c.connectTimeout = 8000; c.readTimeout = timeout
        c.requestMethod = "POST"; c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toByteArray()) }
        return read(c)
    }
    private fun read(c: HttpURLConnection): String {
        val code = c.responseCode
        val s = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
        if (code !in 200..299) {
            val msg = try { JSONObject(s).getJSONObject("error").optString("message") } catch (e: Exception) { s.take(200) }
            throw RuntimeException("HTTP $code: $msg" + if (code == 429) " " + s.take(1500) else "")
        }
        return s
    }
}

/** 16 kHz mono recorder that stops on release, after ~1.2 s of silence, or after 15 s. */
class VoiceRec(private val onLevel: (Float) -> Unit, private val onDone: (ByteArray?) -> Unit) {
    companion object {
        /** Where the level trace of each recording goes (the last few, for tuning the end-of-speech detection). */
        @Volatile var trace: ((String) -> Unit)? = null
    }
    @Volatile private var running = false
    @Volatile var holdMode = false
    /** The last recording was digital silence: the remote sends sound only while its key is held. */
    @Volatile var zeroInput = false
    fun start() {
        if (running) return
        running = true; cancelled = false
        thread(name = "voice") {
            val rate = 16000
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val rec = try { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 6400)) }
                      catch (e: Exception) { null }
            if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) { running = false; rec?.release(); onDone(null); return@thread }
            // a TV box may route the default input to its own (empty) codec: take the remote's USB mic when there is one
            try { if (android.os.Build.VERSION.SDK_INT >= 23) {
                val am = GlassApp.app!!.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
                val usb = am.getDevices(android.media.AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == android.media.AudioDeviceInfo.TYPE_USB_DEVICE || it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET }
                if (usb != null) { rec.setPreferredDevice(usb); trace?.invoke("input: " + usb.productName + " type=" + usb.type) }
            } } catch (e: Exception) {}
            val pcm = ByteArrayOutputStream()
            val buf = ShortArray(1600)   // 100 ms
            rec.startRecording()
            var heard = false; var quietMs = 0; var totalMs = 0; var zeroMs = 0; var live = false; var released = false
            val peaks = ArrayList<Int>(); var floor = 0   // per 100 ms; floor = background noise of the first 300 ms
            while (running && totalMs < 30000) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                var peak = 0
                for (i in 0 until n) { val v = abs(buf[i].toInt()); if (v > peak) peak = v; pcm.write(buf[i].toInt() and 0xFF); pcm.write((buf[i].toInt() shr 8) and 0xFF) }
                onLevel((peak / 12000f).coerceIn(0f, 1f))
                // background level = the quiet moments of the whole recording (15th percentile), not its first 300 ms:
                // with a tap the user often speaks from the very first moment, which made the threshold higher than the voice
                peaks += peak; floor = if (peaks.size < 5) peaks.minOrNull() ?: 0 else peaks.sorted()[peaks.size * 15 / 100]
                val loud = maxOf(1000, floor * 5 / 2)
                totalMs += 100
                if (peak > loud) { heard = true; quietMs = 0 } else quietMs += 100
                // the RF remote streams sound only while its key is held: after real sound, 300 ms of exact digital zeros = the key was released
                if (peak == 0) zeroMs += 100 else { zeroMs = 0; if (peak > 40) live = true }
                if (live && zeroMs >= 300) { released = true; break }
                // fallback when the remote gives no release at all: a long pause after speech
                if (!holdMode && heard && quietMs >= 3500) break
                if (!holdMode && !heard && totalMs >= 8000) break
                if (!holdMode && totalMs >= 1500 && (peaks.maxOrNull() ?: 0) == 0) break
            }
            try { rec.stop() } catch (e: Exception) { }
            rec.release()
            running = false
            if (cancelled) { cancelled = false; return@thread }
            zeroInput = (peaks.maxOrNull() ?: 0) == 0
            android.util.Log.i("GlassAI", "rec: ${totalMs} ms, heard=$heard, floor=$floor, max=${peaks.maxOrNull()}, hold=$holdMode, released=$released")
            trace?.invoke("${java.util.Date()} ${totalMs}ms heard=$heard floor=$floor released=$released hold=$holdMode peaks=" + peaks.joinToString(","))
            onDone(if (heard) wav(clean(pcm.toByteArray(), peaks, maxOf(1000, floor * 5 / 2)), rate) else null)
        }
    }
    fun stop() { running = false }
    /** Stops without delivering anything (a tap too short to be speech). */
    fun cancel() { cancelled = true; running = false }
    @Volatile private var cancelled = false
    val isRunning get() = running

    /** Cuts the silence before and after the speech (keeps 300 ms around it) and raises a quiet recording to a normal level. */
    private fun clean(pcm: ByteArray, peaks: List<Int>, loud: Int): ByteArray {
        val first = peaks.indexOfFirst { it > loud }; val last = peaks.indexOfLast { it > loud }
        if (first < 0) return pcm
        val chunk = 3200   // bytes in 100 ms
        val from = (maxOf(0, first - 3) * chunk).coerceAtMost(pcm.size); val to = minOf(pcm.size, (last + 4) * chunk)
        val out = pcm.copyOfRange(from, maxOf(from, to))
        var peak = 1
        for (i in 0 until out.size / 2) { val v = abs(((out[2 * i + 1].toInt() shl 8) or (out[2 * i].toInt() and 0xFF)).toShort().toInt()); if (v > peak) peak = v }
        val gain = (24000f / peak).coerceIn(1f, 8f)
        if (gain > 1.1f) for (i in 0 until out.size / 2) {
            val v = ((((out[2 * i + 1].toInt() shl 8) or (out[2 * i].toInt() and 0xFF)).toShort()) * gain).roundToInt().coerceIn(-32768, 32767)
            out[2 * i] = (v and 0xFF).toByte(); out[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun wav(pcm: ByteArray, rate: Int): ByteArray {
        val o = ByteArrayOutputStream()
        fun i32(v: Int) { o.write(v and 255); o.write((v shr 8) and 255); o.write((v shr 16) and 255); o.write((v shr 24) and 255) }
        fun i16(v: Int) { o.write(v and 255); o.write((v shr 8) and 255) }
        o.write("RIFF".toByteArray()); i32(36 + pcm.size); o.write("WAVE".toByteArray())
        o.write("fmt ".toByteArray()); i32(16); i16(1); i16(1); i32(rate); i32(rate * 2); i16(2); i16(16)
        o.write("data".toByteArray()); i32(pcm.size); o.write(pcm)
        return o.toByteArray()
    }
}

/** Chat panel of the overlay (AssistActivity). All state lives in AiSession, this only shows it. */
class AiPanel(ctx: Context, private val S: Float, private val L: (String, String) -> String, private val onBack: () -> Unit) : FrameLayout(ctx) {
    private val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; addView(list) }
    private val status: TextView
    private val level = View(ctx)
    private val input: EditText
    private val micBtn: Tile
    /** The screen under the panel, blurred (null until the screenshot arrives, or when there is none). */
    private var under: android.graphics.Bitmap? = null
    private val bg = object : android.graphics.drawable.Drawable() {
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        override fun draw(c: Canvas) {
            val b = bounds; val u = under ?: Backdrop.blurred
            if (u != null) c.drawBitmap(u, null, android.graphics.Rect(b), p)
            // smoked glass: the colours of what is under it stay, the text stays readable
            p.shader = LinearGradient(0f, 0f, 0f, b.height().toFloat(), 0xA60C0F16.toInt(), 0xC8080A0E.toInt(), Shader.TileMode.CLAMP)
            c.drawRect(b, p); p.shader = null
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }
    private var underSharp: android.graphics.Bitmap? = null
    fun setUnder(b: android.graphics.Bitmap?, sharp: android.graphics.Bitmap?) { under = b; underSharp = sharp; (input.background as? LensDrawable)?.src = sharp; invalidate() }

    private fun d(v: Number) = (v.toFloat() * S).roundToInt()
    private fun tv(size: Int, bold: Boolean, col: Int) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size * S); setTextColor(col)
        typeface = Fonts.of(bold)
    }

    init {
        isClickable = true; isFocusable = false   // a clickable root would take the focus on a TV and the remote could not reach the input
        background = bg
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(44, true, Color.WHITE).apply { text = L("ИИ-ассистент", "ШІ-асистент") })
        status = tv(22, false, 0xB3FFFFFF.toInt())
        col.addView(status, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(8) })
        level.background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(0xFFFFB38A.toInt(), 0xFFE59BFF.toInt(), 0xFF8FB4FF.toInt())).apply { cornerRadius = 4 * S }
        level.pivotX = 0f; level.scaleX = 0.05f; level.alpha = 0f
        col.addView(level, LinearLayout.LayoutParams(d(420), d(6)).apply { topMargin = d(10) })
        col.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = d(20); bottomMargin = d(20) })
        val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        micBtn = Tile(ctx, Tile.Kind.CHIP, S).apply {
            title = ""; icon = ctx.getDrawable(R.drawable.ic_mic)
            setOnClickListener { AiSession.mic() }
        }
        bar.addView(micBtn, LinearLayout.LayoutParams(d(64), d(64)))
        input = EditText(ctx).apply {
            hint = L("Напиши вопрос или просьбу и нажми OK", "Напиши питання чи прохання і натисни OK"); setSingleLine()
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 26 * S); setTextColor(Color.WHITE); setHintTextColor(0x80FFFFFF.toInt())
            imeOptions = EditorInfo.IME_ACTION_SEND; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = LensDrawable(this, S, 32f, 0x14FFFFFF)
            setPadding(d(28), 0, d(28), 0)
            setOnEditorActionListener { _, _, _ ->
                val t = text.toString().trim()
                if (t.isNotEmpty()) { setText(""); AiSession.ask(t, null) }
                true
            }
        }
        bar.addView(input, LinearLayout.LayoutParams(0, d(64), 1f).apply { leftMargin = d(20) })
        col.addView(bar)
        col.addView(tv(19, false, 0x99FFFFFF.toInt()).apply {
            text = L("Держи кнопку микрофона, пока говоришь, отпусти, когда закончишь. Новый вопрос прерывает старый  ·  Назад: вернуться",
                     "Тримай кнопку мікрофона, поки говориш, відпусти, коли закінчиш. Нове питання перериває старе  ·  Назад: повернутися")
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(14) })
        addView(col, LayoutParams(-1, -1).apply { setMargins(d(160), d(80), d(160), d(60)) })
    }

    fun open() {
        alpha = 0f; animate().alpha(1f).setDuration(220).start()
        micBtn.requestFocus(); post { if (!micBtn.isFocused && !input.isFocused) micBtn.requestFocus() }
        render()
    }

    fun hideKeyboard() = (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(windowToken, 0)

    fun render() {
        val m = AiSession.msgs
        // a bubble keeps the message it was made for: when old messages are dropped, rebuild instead of shifting texts between user and assistant styles
        if (list.childCount > m.size || (0 until list.childCount).any { list.getChildAt(it).tag !== m[it] }) list.removeAllViews()
        for (i in 0 until list.childCount) (list.getChildAt(i) as TextView).apply { text = m[i].text; alpha = if (m[i].failed) .5f else 1f }
        var added = false
        for (i in list.childCount until m.size) { bubble(m[i].text, m[i].user).tag = m[i]; added = true }
        if (added) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        status.text = AiSession.statusText()
        level.alpha = if (AiSession.listening) 1f else 0f
        level.scaleX = 0.05f + AiSession.level * 0.95f
    }

    /** A glass pill: tinted fill, light from above, rim bright at the top left (as the home tiles). */
    private fun glass(radius: Float, fill: Int, top: Int) = object : android.graphics.drawable.Drawable() {
        val p = Paint(Paint.ANTI_ALIAS_FLAG); val r = android.graphics.RectF(); val rad = radius * S
        override fun draw(c: Canvas) {
            r.set(bounds); p.style = Paint.Style.FILL; p.shader = null; p.color = fill; c.drawRoundRect(r, rad, rad, p)
            p.shader = LinearGradient(0f, r.top, 0f, r.top + r.height() * .55f, top, 0, Shader.TileMode.CLAMP); c.drawRoundRect(r, rad, rad, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = maxOf(1f, 1.6f * S); r.inset(p.strokeWidth / 2, p.strokeWidth / 2)
            p.shader = LinearGradient(r.left, r.top, r.right, r.bottom, 0x99FFFFFF.toInt(), 0x14FFFFFF, Shader.TileMode.CLAMP); c.drawRoundRect(r, rad, rad, p)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    private fun bubble(t: String, user: Boolean): TextView {
        val v = tv(if (user) 26 else 28, user, if (user) 0xFFE9D5FF.toInt() else Color.WHITE).apply {
            text = t; setLineSpacing(0f, 1.25f)
            background = LensDrawable(this, S, 26f, if (user) 0x48A065D8 else 0x22FFFFFF, underSharp, 0)
            setPadding(d(24), d(16), d(24), d(16))
        }
        list.addView(v, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(14); gravity = if (user) Gravity.END else Gravity.START })
        return v
    }

    /** Keep remote navigation inside this overlay. */
    override fun focusSearch(focused: View?, direction: Int): View? {
        val next = super.focusSearch(focused, direction)
        var v: View? = next
        while (v != null) { if (v === this) return next; v = v.parent as? View }
        return focused
    }

    fun onKey(e: KeyEvent): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN && e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && micBtn.isFocused) { input.requestFocus(); return true }
        if (e.action == KeyEvent.ACTION_DOWN && e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT && input.isFocused && input.selectionStart == 0) { micBtn.requestFocus(); return true }
        if (e.keyCode == KeyEvent.KEYCODE_VOICE_ASSIST || e.keyCode == KeyEvent.KEYCODE_SEARCH) {
            if (e.action == KeyEvent.ACTION_UP) AiSession.mic()
            return true
        }
        if (e.keyCode == KeyEvent.KEYCODE_BACK || e.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (e.action == KeyEvent.ACTION_UP) onBack()
            return true
        }
        return false
    }
}

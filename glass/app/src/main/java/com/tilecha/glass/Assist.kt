package com.tilecha.glass

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioFormat
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** Assistant state shared by the overlay, the mic key service and the tools: survives the overlay closing. */
object AiSession {
    class Msg(val user: Boolean, var text: String) { var failed = false }
    interface Panel { fun refresh(); fun leave() }

    val msgs = mutableListOf<Msg>()           // main thread only
    private val history = mutableListOf<Gemini.Turn>()
    @Volatile var panel: Panel? = null
    var listening = false; private set
    var level = 0f; private set
    private var status: String? = null
    private val ui = Handler(Looper.getMainLooper())
    private val job = AtomicInteger()
    lateinit var app: Context; private set
    /** The app the user was in when the assistant was called (context for the model). */
    @Volatile var fgPkg: String? = null

    fun init(c: Context) {
        if (::app.isInitialized) return
        app = c.applicationContext
        VoiceRec.trace = { line -> try { val f = java.io.File(app.filesDir, "mic_trace.txt"); val old = if (f.exists()) f.readLines().takeLast(19) else emptyList(); f.writeText((old + line).joinToString("\n") + "\n") } catch (e: Exception) { } }
        warmTts()
    }
    fun prefs(): SharedPreferences = app.getSharedPreferences("glass", Context.MODE_PRIVATE)
    private fun key() = prefs().getString("gemini_key", "")?.trim().orEmpty()
    fun lang() = prefs().getString("lang", "ru") ?: "ru"
    fun L(ru: String, uk: String) = when (lang()) { "uk" -> uk; "en" -> En.t(ru); else -> ru }

    fun statusText(): String = status ?: if (key().isEmpty()) L("Нет ключа Gemini API: Настройки лаунчера → ИИ", "Немає ключа Gemini API: Налаштування лаунчера → ШІ")
        else L("Готов. Модель: ", "Готовий. Модель: ") + (prefs().getString("ai_model", null) ?: "Gemini")
    private fun setStatus(s: String?) { status = s; refresh() }
    private fun refresh() { panel?.refresh() }

    private val rec = VoiceRec({ l -> ui.post { level = l; refresh() } }, { wav -> ui.post { onRecorded(wav) } })

    /** Remote mic key / mic button: start listening, or stop and send; always cuts off the current answer. */
    fun mic() {
        stopVoice()
        if (rec.isRunning) { rec.stop(); return }
        if (key().isEmpty()) { setStatus(null); return }
        job.incrementAndGet()             // a newer request: the previous answer is dropped
        listening = true; setStatus(L("Слушаю…", "Слухаю…"))
        rec.holdMode = false; rec.start()
    }


    /** Hold-to-talk: recording starts on the key press and stops on release (no cut at a pause). */
    fun holdStart() {
        stopVoice()
        if (rec.isRunning) { rec.stop(); return }
        if (key().isEmpty()) { setStatus(null); return }
        job.incrementAndGet()
        listening = true; setStatus(L("Слушаю…", "Слухаю…"))
        rec.holdMode = true; rec.start()
    }
    /** Key released: send what was said. A tap too short for speech only shows how to use it. */
    fun holdEnd(tap: Boolean) {
        if (!rec.isRunning) return
        // a short press (many RF remotes send press and release at once): keep listening, stop after a pause or on the next press
        if (tap) { rec.holdMode = false; setStatus(L("Слушаю… отпусти кнопку, когда закончишь", "Слухаю… відпусти кнопку, коли закінчиш")) } else rec.stop()
    }
    fun cancel() { job.incrementAndGet(); rec.stop(); stopVoice(); listening = false; setStatus(null) }

    private fun onRecorded(wav: ByteArray?) {
        listening = false; level = 0f
        if (wav == null) {
            if (rec.zeroInput) setStatus(L("Пульт не передаёт звук. Держи кнопку микрофона, пока говоришь.", "Пульт не передає звук. Тримай кнопку мікрофона, поки говориш."))
            else setStatus(L("Ничего не услышал. Держи кнопку микрофона и говори.", "Нічого не почув. Тримай кнопку мікрофона і говори."))
            return
        }
        ask(null, wav)
    }

    fun ask(text: String?, wav: ByteArray?, done: ((String) -> Unit)? = null) {
        if (key().isEmpty()) { setStatus(null); done?.invoke(L("Нет ключа Gemini API на телевизоре", "Немає ключа Gemini API на телевізорі")); return }
        val id = job.incrementAndGet()
        stopVoice()
        val um = Msg(true, text ?: "🎤 …"); msgs += um
        // asked over a film or an app: the overlay goes at once so watching goes on; the answer comes as a bubble and voice
        if (done == null && panel != null && prefs().getBoolean("ai_watch", true) && fgPkg.let { it != null && it != app.packageName }) {
            panel?.leave(); panel = null
            GlassAccess.inst?.bubble(L("Думаю", "Думаю") + (if (text != null) ": " + text.take(120) else "…"), 0)
        }
        while (msgs.size > 40) msgs.removeAt(0)
        setStatus(L("Думаю…", "Думаю…"))
        val p = prefs(); val k = key(); val hist = history.toList()
        val said = AtomicReference(text)
        thread {
            val tools = AgentTools(app) { job.get() == id }
            // Voice: first a transcript that knows the app and channel names, then the agent works from text
            // (better names, smaller and faster requests). The audio goes along only if the transcript failed.
            var heard: String? = null
            if (wav != null) {
                heard = try { Gemini.transcribe(p, k, wav, tools.hints()) } catch (e: Exception) { null }
                android.util.Log.i("GlassAI", "heard: $heard")
                if (job.get() != id) return@thread
                said.set(heard); ui.post { um.text = heard?.ifBlank { null } ?: "🎤"; refresh(); if (panel == null && !heard.isNullOrBlank()) GlassAccess.inst?.bubble(L("Думаю: ", "Думаю: ") + heard.take(120), 0) }
                if (heard != null && heard.isBlank()) { ui.post { if (job.get() == id) setStatus(L("Не расслышал. Нажми микрофон и скажи ещё раз.", "Не розчув. Натисни мікрофон і скажи ще раз.")) }; return@thread }
            }
            val res = runCatching {
                Gemini.agent(p, k, hist, heard ?: text, if (heard == null) wav else null, tools.system(fgPkg), tools.decls(), { n, a -> tools.call(n, a) }, { job.get() == id })
            }
            res.onSuccess { android.util.Log.i("GlassAI", "answer: ${it.take(200)}") }
            ui.post {
                if (job.get() != id) return@post   // a newer request took over
                res.onSuccess { a ->
                    val ans = a.ifBlank { L("Готово.", "Готово.") }
                    history += Gemini.Turn(true, said.get().orEmpty().ifBlank { "(голос)" }); history += Gemini.Turn(false, ans)
                    while (history.size > 24) history.removeAt(0)
                    msgs += Msg(false, ans); setStatus(null); done?.invoke(ans)
                    if (panel == null) GlassAccess.inst?.bubble(ans, (3000L + ans.length * 70L).coerceIn(6000L, 30000L))
                    say(ans, id)
                }.onFailure { e ->
                    um.failed = true
                    val m = if (e is java.io.IOException) L("Нет связи с ИИ: проверь интернет или VPN.", "Немає звʼязку з ШІ: перевір інтернет або VPN.") else L("Ошибка: ", "Помилка: ") + (e.message ?: e.javaClass.simpleName).take(160)
                    setStatus(m); done?.invoke(m); if (panel == null) GlassAccess.inst?.bubble(m, 5000)
                }
            }
        }
    }

    // ---------- voice ----------
    private var track: android.media.AudioTrack? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var reloaded = false
    private fun warmTts() {
        tts = TextToSpeech(app) { st -> ttsReady = st == TextToSpeech.SUCCESS }.also { t ->
            // over a playing film: the film gets quieter while the answer is spoken (ducking), it does not stop
            t.setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(if (android.os.Build.VERSION.SDK_INT >= 26) android.media.AudioAttributes.USAGE_ASSISTANT else android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
            t.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                override fun onStart(id: String?) { duck(true) }
                override fun onDone(id: String?) { duck(false) }
                @Deprecated("old API") override fun onError(id: String?) { duck(false) }
            })
        }
    }
    private var focusReq: android.media.AudioFocusRequest? = null
    private fun duck(on: Boolean) {
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (android.os.Build.VERSION.SDK_INT < 26) {   // Android 7: old focus API
            @Suppress("DEPRECATION") if (on) am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK) else am.abandonAudioFocus(null)
            return
        }
        if (on) { val r = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ASSISTANT).build()).build(); focusReq = r; am.requestAudioFocus(r) }
        else focusReq?.let { am.abandonAudioFocusRequest(it); focusReq = null }
    }
    fun stopVoice() {
        try { track?.stop(); track?.release() } catch (e: Exception) { }
        track = null
        try { tts?.stop() } catch (e: Exception) { }
    }
    /** ai_voice: 0 off, 1 the TV's own voice (instant), 2 Gemini voice (nicer, a few seconds slower). */
    private fun say(text: String, id: Int) {
        when (prefs().getInt("ai_voice", 1)) {
            0 -> return
            2 -> geminiSay(text, id, true)
            else -> localSay(text, id)
        }
    }
    private fun geminiSay(text: String, id: Int, fallback: Boolean) {
            thread {
                val pcm = try { Gemini.speak(prefs(), key(), text) } catch (e: Exception) { null }
                ui.post {
                    if (job.get() != id) return@post
                    if (pcm == null) { if (fallback) localSay(text, -1); return@post }
                    stopVoice()
                    val t = android.media.AudioTrack(AudioManager.STREAM_MUSIC, 24000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT, pcm.size, android.media.AudioTrack.MODE_STATIC)
                    t.write(pcm, 0, pcm.size); t.play(); track = t
                }
            }
    }
    /** The device voice; [id] >= 0: when the device has no voice for the language (TV boxes without Russian), Gemini speaks. */
    private fun localSay(text: String, id: Int = -1) {
        val t = tts ?: run { if (id >= 0) geminiSay(text, id, false); return }
        // the engine may have been installed after Glass started: bind again once
        if (!ttsReady && !reloaded) { reloaded = true; reloadTts(); ui.postDelayed({ localSay(text, id) }, 2500); return }
        if (!ttsReady) { ui.postDelayed({ if (ttsReady) localSay(text, id) else if (id >= 0) geminiSay(text, id, false) }, 1500); return }
        val cyr = Regex("[а-яёіїєґА-ЯЁІЇЄҐ]").containsMatchIn(text)
        val uk = Regex("[іїєґІЇЄҐ]").containsMatchIn(text) || (lang() == "uk" && !Regex("[ыэъЫЭЪ]").containsMatchIn(text))
        val code = if (!cyr) "en" else if (uk) "uk" else "ru"
        // the voice picked in settings for this language (pref tts_voice_<lang>), otherwise the engine's default for it
        val want = prefs().getString("tts_voice_$code", null)
        val v = want?.let { n -> try { t.voices?.firstOrNull { it.name == n } } catch (e: Exception) { null } }
        val loc = when (code) { "uk" -> java.util.Locale("uk", "UA"); "en" -> java.util.Locale.US; else -> java.util.Locale("ru", "RU") }
        val has = v != null || try { t.isLanguageAvailable(loc) >= TextToSpeech.LANG_AVAILABLE && !(t.voices ?: emptySet()).none { it.locale.language == loc.language && !it.isNetworkConnectionRequired && "notInstalled" !in it.features } } catch (e: Exception) { false }
        if (has) reloaded = false
        if (!has && !reloaded) {
            // voices downloaded after the engine was bound (RHVoice) are not seen until it is bound again
            reloaded = true; android.util.Log.i("GlassAI", "tts: no voice for $code, reloading the engine")
            try { t.shutdown() } catch (e: Exception) { }
            ttsReady = false; warmTts()
            ui.postDelayed({ localSay(text, id) }, 2500); return
        }
        if (!has && id >= 0) { android.util.Log.i("GlassAI", "tts: no device voice for $code, Gemini speaks"); geminiSay(text, id, false); return }
        if (v != null) t.voice = v else t.language = loc
        if (t.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ai") == TextToSpeech.ERROR && id >= 0) geminiSay(text, id, false)
    }
    /** Installed voices for Russian, Ukrainian and English: (language code, voice name). */
    /** Rebinds the engine so voices downloaded since are listed (the voice menu calls it on opening). */
    fun reloadTts() { try { tts?.shutdown() } catch (e: Exception) { }; ttsReady = false; warmTts() }
    fun voices(): List<Pair<String, String>> = try {
        (tts?.voices ?: emptySet()).filter { it.locale.language in setOf("ru", "uk", "en") && !it.isNetworkConnectionRequired }
            .sortedWith(compareBy({ it.locale.language }, { it.name })).map { it.locale.language to it.name }
    } catch (e: Exception) { emptyList() }
    fun sayTest(code: String, name: String) {
        prefs().edit().putString("tts_voice_$code", name).apply()
        localSay(when (code) { "uk" -> "Привіт! Я говоритиму цим голосом."; "en" -> "Hi! I will speak with this voice."; else -> "Привет! Я буду говорить этим голосом." })
    }
}

/** Translucent overlay with the chat. Opens over any app; Back returns to that app. */
class AssistActivity : Activity(), AiSession.Panel {
    private lateinit var panel: AiPanel
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        AiSession.init(this)
        // The TV's firmware turns the remote's mic key into this intent before any service sees the key.
        // A text field focused in the app underneath: voice typing into it instead of the assistant.
        val voice = intent?.action.let { it != null && it != Intent.ACTION_MAIN }
        val held = voice && GlassAccess.inst?.inHold() == true
        if (held && GlassAccess.inst?.holdField == true) { finish(); return }   // that press went to voice typing
        if (!held && voice && AiSession.panel == null && GlassAccess.inst?.micForField() == true) { finish(); return }
        if (intent?.getStringExtra("fg") == null) AiSession.fgPkg = GlassAccess.inst?.let { it.lastPkg ?: it.currentApp() }
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        val dm = resources.displayMetrics
        val s = maxOf(dm.widthPixels, dm.heightPixels) / 1920f
        panel = AiPanel(this, s, AiSession::L) { AiSession.cancel(); finish() }
        setContentView(panel)
        AiSession.panel = this
        // glass over whatever is under it: a blurred screenshot first (our window is still invisible), then fade in
        panel.alpha = 0f
        var shown = false
        val show = { b: Pair<Bitmap, Bitmap>? -> if (!shown && !isFinishing) { shown = true; panel.setUnder(b?.second, b?.first); panel.open() } }
        GlassAccess.inst?.blurredScreen { show(it) } ?: show(null)
        panel.postDelayed({ show(null) }, 700)
        handle(intent)
    }
    override fun onNewIntent(i: Intent?) { super.onNewIntent(i); handle(i) }
    private fun handle(i: Intent?) {
        i?.getStringExtra("fg")?.let { AiSession.fgPkg = it }
        val a = i?.action
        val voice = a != null && a != Intent.ACTION_MAIN
        if (voice && GlassAccess.inst?.inHold() == true) return   // already recording since the press
        if (voice) {
            // a held mic key on some remotes (X96 and others) repeats the firmware's voice intent several times a second:
            // repeats are the same press, not "stop"; a real second press comes after a pause
            val now = System.currentTimeMillis(); val gap = now - lastVoiceIntent; lastVoiceIntent = now
            if (AiSession.listening && gap < 1500) return
        }
        if (i?.getBooleanExtra("listen", false) == true || voice) AiSession.mic()
    }
    companion object { @Volatile private var lastVoiceIntent = 0L }
    override fun onResume() { super.onResume(); AiSession.panel = this; panel.render() }
    override fun onStop() {
        super.onStop()
        if (AiSession.panel === this) AiSession.panel = null
        if (!isFinishing) finish()     // Home or an app opened over us: the overlay is done
    }
    override fun refresh() = panel.render()
    override fun leave() { panel.hideKeyboard(); if (AiSession.panel === this) AiSession.panel = null; finish() }
    override fun dispatchKeyEvent(e: KeyEvent): Boolean { if (panel.onKey(e)) return true; return super.dispatchKeyEvent(e) }
    override fun finish() { super.finish(); overridePendingTransition(0, 0) }
}

/** What the model can do on the TV. Runs on the assistant's worker thread. */
class AgentTools(private val ctx: Context, private val alive: () -> Boolean) {
    private val ui = Handler(Looper.getMainLooper())
    private val pm = ctx.packageManager
    private var launchedAt = 0L
    private var searches = 0

    private fun apps(): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>()
        for (cat in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER))
            for (r in pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(cat), 0)) {
                val p = r.activityInfo.packageName
                if (p != ctx.packageName && !out.containsKey(p)) out[p] = r.loadLabel(pm).toString()
            }
        return out.map { it.key to it.value }
    }
    private fun label(p: String) = try { pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() } catch (e: Exception) { p }

    /** Names the user may say: app labels and favourite / popular channel names (for the speech recognizer). */
    fun hints(): String {
        val ch = Channels.list.ifEmpty { Channels.cached(ctx, anyAge = true) ?: emptyList() }.also { if (Channels.list.isEmpty()) Channels.list = it }
        val fav = try { Channels.favList(ctx).map { it.name } } catch (e: Exception) { emptyList() }
        return (apps().map { it.second } + fav).distinct().joinToString(", ").take(1500)   // only a few names: a long list makes the recognizer "hear" them
    }

    /** The app's own search screen, if it has one (ACTION_SEARCH): works for any app that supports it. */
    private fun searchActivity(p: String) = pm.queryIntentActivities(Intent(Intent.ACTION_SEARCH).setPackage(p), 0).firstOrNull()?.activityInfo

    /** Rough phonetic key: transliteration differences (й/ий/ый, х/kh, и/і/y) do not matter. */
    private fun skel(s: String): String {
        var x = Channels.norm(s)
        for ((a, b) in listOf("shch" to "sh", "kh" to "h", "ts" to "c", "yy" to "i", "iy" to "i", "yi" to "i", "ij" to "i", "yu" to "u", "ya" to "a", "ye" to "e", "j" to "i", "y" to "i", "w" to "v", "x" to "ks"))
            x = x.replace(a, b)
        return x.replace(Regex("(.)\\1+"), "$1")
    }
    private fun similarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (minOf(a.length, b.length) >= 4 && (b.startsWith(a) || a.startsWith(b))) return 0.92
        if (minOf(a.length, b.length) >= 5 && (a in b || b in a)) return 0.85
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = d[0]; d[0] = i
            for (j in 1..b.length) { val t = d[j]; d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1); prev = t }
        }
        return 1.0 - d[b.length].toDouble() / maxOf(a.length, b.length)
    }

    private val ANIME_APP = Regex("anixart|anime|anilibria|animego|shikimori|crunchyroll|jutsu|аниме|аніме", RegexOption.IGNORE_CASE)
    private val FILM_APP = Regex("rezka|kino|film|movie|lampa|filmix|kinopub|cinema|netflix|primevideo|amazon\\.avod|disney|hbo|\\bmax\\b|megogo|sweet\\.?tv|kyivstar|okko|ivi|kinopoisk|wink|start\\.ru|apple\\.atve|plex|jellyfin|emby|stremio|кино|фильм|фільм|zona|hdvideo", RegexOption.IGNORE_CASE)
    /** Installed apps by what they hold, guessed from package and name (works for any app the user installs later). */
    private fun mediaApps(): String {
        val all = apps()
        fun pick(r: Regex) = all.filter { r.containsMatchIn(it.first + " " + it.second.lowercase()) }.joinToString(", ") { "${it.second} (${it.first})" }
        val anime = pick(ANIME_APP)
        val films = pick(FILM_APP)
        val streams = pick(Regex("twitch|kick\\.|trovo|vkplay|vk\\.live", RegexOption.IGNORE_CASE))
        return buildString {
            if (anime.isNotEmpty()) append("\nAnime apps here: $anime.")
            if (films.isNotEmpty()) append("\nFilm and series apps here: $films.")
            if (streams.isNotEmpty()) append("\nLive streaming apps here: $streams (streamers, live streams).")
            append("\nWhere content goes: anime -> an anime app; films and series -> a film/series app; a streamer or live stream -> a streaming app; clips, music, trailers, bloggers -> YouTube. " +
                "If the user names the app, use it. If several installed apps fit and the user did not say which, and the watch log below does not show where this title was watched, ask ONE short question naming those apps (e.g. «Где включить: Twitch или YouTube?») and wait for the answer; do nothing before it. If only one fits, use it without asking.")
        }
    }

    /** What was played through the assistant (title, app, season, episode), newest last: lets "включи наруто" continue where the user is. */
    private fun watchLog(): String {
        val a = try { JSONArray(AiSession.prefs().getString("watch_log", "[]")) } catch (e: Exception) { JSONArray() }
        if (a.length() == 0) return ""
        return "\nWatch log (what you started before, newest last): " + (0 until a.length()).joinToString("; ") { i ->
            val o = a.getJSONObject(i); "${o.optString("title")} in ${o.optString("app")}" + (o.optString("season").takeIf { it.isNotBlank() }?.let { ", season $it" } ?: "") +
                (o.optString("episode").takeIf { it.isNotBlank() }?.let { ", episode $it" } ?: "") + (o.optString("voice").takeIf { it.isNotBlank() }?.let { ", voice-over $it" } ?: "") + " (${o.optString("date")})"
        }
    }
    private fun rememberWatch(a: JSONObject): JSONObject {
        val arr = try { JSONArray(AiSession.prefs().getString("watch_log", "[]")) } catch (e: Exception) { JSONArray() }
        val title = a.optString("title").trim(); if (title.isEmpty()) return err("title is empty")
        val keep = JSONArray()
        for (i in 0 until arr.length()) { val o = arr.getJSONObject(i); if (!o.optString("title").equals(title, true)) keep.put(o) }
        keep.put(JSONObject().put("title", title).put("app", a.optString("app")).put("season", a.optString("season")).put("episode", a.optString("episode")).put("voice", a.optString("voice"))
            .put("date", java.text.SimpleDateFormat("d.MM", java.util.Locale.US).format(java.util.Date())))
        val out = JSONArray(); for (i in maxOf(0, keep.length() - 25) until keep.length()) out.put(keep.get(i))
        AiSession.prefs().edit().putString("watch_log", out.toString()).apply()
        return ok("remembered")
    }
    private fun channelNames(): String {
        val ch = Channels.list.ifEmpty { Channels.cached(ctx, anyAge = true) ?: emptyList() }.also { if (Channels.list.isEmpty()) Channels.list = it }
        val fav = try { Channels.favList(ctx) } catch (e: Exception) { emptyList() }
        return (fav + ch).map { it.name }.distinct().joinToString(", ").take(5000)
    }
    /** The assistant's own notes about apps that are installed now. */
    private fun appTips(): String {
        val all = try { JSONObject(AiSession.prefs().getString("app_tips", "{}")!!) } catch (e: Exception) { return "" }
        val inst = apps().map { it.first }.toSet()
        val sb = StringBuilder()
        for (k in all.keys()) { if (k !in inst) continue; val arr = all.optJSONArray(k) ?: continue
            sb.append("\n").append(label(k)).append(" (").append(k).append("): ").append((0 until arr.length()).joinToString("; ") { arr.getString(it) }) }
        return if (sb.isEmpty()) "" else "\nYour notes about apps:" + sb.toString().take(3000)
    }
    private fun qualityPref(): String = AiSession.prefs().getString("ai_quality", "max").let { if (it.isNullOrBlank() || it == "max") "max (the highest available)" else it }
    fun system(fg: String?): String {
        val now = java.text.SimpleDateFormat("d MMMM yyyy, HH:mm, EEEE", java.util.Locale("ru")).format(java.util.Date())
        val screen = when (fg) { null, ctx.packageName -> "the launcher's home screen"; else -> "${label(fg)} ($fg)" }
        return "You are the voice assistant (Gemini) built into the Glass launcher on the user's Android TV in Ukraine. You are not Salute, Alice or Sber. Now: $now, Europe/Kyiv.\n" +
            "Your built-in knowledge is out of date. For anything that may have changed (news, events, people, prices, exchange rates, weather, sports, releases, versions, schedules, anything 'latest', 'new' or 'current') call web_search first and answer from its results (PAGE sections hold the text of the top pages, take exact figures from there; use read_page for another link if needed), checking dates against today. Never say you have no internet access or cannot find data before you have tried search and read_page.\n" +
            "You control this TV with functions. When the user asks to do something (open, launch, turn on/off, play, find, switch, volume, VPN, settings), do it with functions instead of explaining how. " +
            (AiSession.prefs().getString("city_name", null)?.let { "The user's city (weather and other local questions, unless another is named): $it. " } ?: "") +
            "WATCHING (films, series, anime, streams): do NOT web_search first, go straight to the app (web_search only if the app finds nothing, to get the exact title); pick the app by the rules below, open_app, then app_search if has_search, otherwise its search button/field (click, type_text with submit), open the best matching title, and KEEP GOING until the video is actually playing: a title page, a season picker, an episode list, a voice-over/translation/player/server/quality chooser are NOT the end, press through them (click the play/watch/Смотреть button, the season, the episode, the first voice-over, in a quality chooser the quality from the QUALITY rule). If a key press is not available, click the visible item by its text instead. Search for the title exactly as the user said it, every word («1+1 дома» is not «1+1»). If the film app cannot be operated (its search does not open), do NOT play the film from YouTube or another source instead: tell the user what failed. Pages open slowly on weak TV boxes: if a click on a title looked like it did nothing, call screen once before anything else, and never press back or search again while you may already be on the title page. Check the screen after each step; stop only when the screen is a player (no lists, playback controls or an empty screen with time). Never reply before that, unless the title truly does not exist in the app. " +
            "Seasons: in many apps (Anixart and other anime apps especially) every season or part is a SEPARATE title with its own name. Use your knowledge of the franchise to find which title is the asked season (e.g. Наруто season 2 = «Наруто: Ураганные хроники» / Naruto Shippuden; Атака титанов season 4 = «Атака титанов: Финал»; Ван-Пис is one long title) and search that title; if unsure, open the franchise's titles in the search results and compare by year and episode count. In apps with one page per series (HDrezka, Netflix...), choose the season in its season tab/list/dropdown, then the episode. In HDrezka-like apps the season list depends on the chosen voice-over (озвучка / перевод): if the wanted season is missing, open the voice-over list and pick another one (try the big ones first: LostFilm, HDrezka Studio, Кубик в Кубе, NewStudio, Пифагор, Дубляж, Оригинал), then open the season list again; repeat until the season is there. Clicking a dropdown (e.g. \"Сезон 9\") opens its list, then click the wanted item in it. " +
            "Episode lists: find the episode by its text (\"Серия 5\" / \"5 серия\" / \"Эпизод 5\" / just 5); if not visible, scroll with key down/right and look again. " +
            "On a title page start with its play button (Смотреть / Watch / Play, usually at the top): it starts the film or opens the choice of voice-over, season and episode. A list of episodes with release dates further down is only a schedule, its rows (the eye icon = mark as watched) do NOT play anything: never click them. If a page shows only the side menu, it is still loading: call screen again, do not scroll. The seasons shown after choosing a voice-over are ALL it has: if the needed one is not there, do not open the other seasons and do not scroll, go straight to the next voice-over you have not tried yet (older series: NovaFilm, LostFilm, Fox, dubbed versions). When the player has opened, the job is done: remember_watch and answer. If the play button is not listed, press key up until it appears. " +
            "Continue watching: when the user names a series/anime without an episode (or says продолжи / дальше / следующую), play the episode that is next in the queue: if the app shows where the user stopped (Продолжить, a watched mark, a progress bar, История), use that; otherwise take the watch log below and play the episode after the last one logged (same season), or episode 1 if it is not in the log. Say which season and episode you started. " +
            "After a film/episode starts playing, call remember_watch with the title as the user knows it, the app label, season, episode and the voice-over you chose. Voice-over: if the user names one (\"в LostFilm\", \"с озвучкой Кубик в Кубе\", \"в оригинале\"), use it and remember it: from then on it is the main one for that title (and the default for new titles in that app); otherwise, for a title in the watch log use the same voice-over again; for a new title in an app use the voice-over most used in that app in the log; only if neither fits take the first one that has the needed season. " +
            "APPS: everything works in ANY installed app (the user may add Netflix, Prime Video, Disney+, Megogo, Sweet.tv, Kyivstar TV, Kinopoisk, Okko, Apple TV, Max, Plex, Kodi, music, sport, news apps...), not only the ones named here. Common patterns: a profile picker on start (\"Кто смотрит?\", \"Who's watching?\"): pick the profile the user named, else the first one that is not Kids/Дети. Search: an icon or item Поиск/Search (often in a left menu); if the app opens its own on-screen keyboard instead of a text field, click its letters one by one or use the field when one appears. Series pages: a season dropdown or tabs (Сезон 2 / Season 2), then the episode list. Voice-over or language in apps like Netflix is the audio track: in the player open «Аудио и субтитры» / «Audio & Subtitles» / the speech-bubble icon and choose the language or dub there; subtitles in the same menu. Many paid services pick the quality by themselves and have no quality menu: then skip the quality step. Music apps: search, then the song/artist/playlist, then play. File players (VLC...): browse folders, then the file. For an app you have not used before: read the screen, find search and menus like a person would; when you learn something about an app that is not obvious (where search is, how seasons/voice-over/quality are switched, which profile, what to press to start), call remember_app_tip so next time you go straight there. Your notes about apps are below; trust them. " +
            "QUALITY: wanted quality = " + qualityPref() + ". In a quality chooser before playing pick it (max = the highest resolution listed, e.g. 2160p > 1080p > 720p; Авто/Auto is not max). After an episode or film starts, if its player has a quality setting (a gear/settings icon, «Качество», «Quality», «Настройки» → «Качество»), set it to the wanted quality there too, then make sure the video plays again and the player controls are closed. If the user asks for another quality now (\"поставь 720\", \"качество получше/похуже\", \"максимальное\"), open that menu in the playing video and change it; if they say it as a lasting wish (\"всегда ставь 720\", \"по умолчанию максимальное\"), also call set_quality_preference. " +
            "SEEKING: for \"перемотай на 10 минут вперёд\", \"назад на 30 секунд\", \"на 1:20:00\", \"в начало\", \"пропусти опенинг\" (= +90 s) call seek (it needs the player controls with the time bar on screen: if it says no seek bar, press key down once (never ok: it pauses) and call seek again; as a last resort key right/left usually jump 10 s each). " +
            "Prefer click by text over arrow keys; use arrows only when click fails. Buttons without text are listed as icon <name> (e.g. icon search IB = search): click them by that text. Streaming apps like Twitch are web apps: their screen still lists texts, search through their search icon. YouTube is for clips, music, trailers, bloggers. " +
            "Be quick: click and key already return the new screen, do not call screen right after them; do not explain steps, just do them; when the next 2-5 actions are clear from the screen (e.g. click the season, then the episode), send them together with do_steps (only actions on items you can see on the screen by their text; never a blind run of arrow keys). " +
            "CHECK BEFORE PLAYING: on the details page, before pressing play, make sure its title (and year, if the user chose by year) is the one you picked; if it is another film (a recommendation, a different year), go back and pick again. After play starts, check the player or page still shows that title. " +
            "SEVERAL TITLES: when the search shows several different works with the same or a similar name (different years, film vs series, remakes) and the user did not say which, do not scroll around guessing: stop and ask ONE short question listing them numbered as they appear on the screen, top to bottom, with year and type, e.g. \"Нашёл несколько: 1) Желание, 2009, фильм; 2) Желание, 2017, сериал; 3) Желание, 1978. Какое включить?\". Leave that screen as it is. The user may answer with a number (\"второй\"), a position (\"последний\", \"второй снизу\" = counted from the bottom of your list), a year (\"тот что 2009\"), a detail (\"сериал\", \"с Кейт Бланшетт\" - check the cards), or \"этот\" (= the item focused on the screen now): call screen, pick that item and go on to play it. If only one result fits the user words exactly (title and year), just take it. Never reply that it is done or playing unless the last screen is the player; if you really cannot get there, say exactly where you stopped and why. " +
            "Use the direct functions when they fit: youtube_play ONLY for clips, music, trailers, bloggers or when the user says YouTube / ютуб; NEVER for a film, series, cartoon or anime while a film/series/anime app is installed (those are watched in that app, see below), tv_channel for live TV channels (Первый, Мир, Дом кино... ; if it answers with the closest names, retry with the right one). Anything else works in ANY installed app, also ones you have never seen: open_app (it returns the screen and whether the app has_search), then app_search if it has search, else operate the app like a person with a remote: read the screen, click items by their text, type_text into fields, key up/down/left/right/ok to move focus on TV-style screens, back to go back. Check the screen after each step. " +
            "Opening an app is only the first step: if the user asked for something inside it (connect a VPN, find a film, turn a setting on), keep going with screen and click until it is actually done, and only then reply. If a system dialog asks for permission for what the user requested, accept it.\n" +
            "After an action reply with one short sentence. Otherwise answer briefly (1-3 sentences), plain text, no markdown or links, in the user's language (Russian, Ukrainian or English).\nLauncher settings you can change yourself: weather city (set_weather_city; it also sets the clock time zone), wallpaper (set_wallpaper). Never press the home key to go to the launcher: use open_app with package com.tilecha.glass or key home (it opens the launcher safely).\n" +
            "On screen now: $screen.\nInstalled apps (label: package): " + apps().joinToString("; ") { "${it.second}: ${it.first}" } +
            mediaApps() + watchLog() + appTips() + recipes() + "\nLive TV channels that work now (favourites first): " + channelNames() + "\nUse tv_channel only when the request clearly names one of these channels (or says канал / телеканал / эфир). Anything else (a blogger, show, song, film, YouTube channel, unknown word) goes to youtube_play or the matching app, never to a random TV channel."
    }

    fun decls(): JSONArray {
        fun f(name: String, desc: String, vararg ps: Triple<String, String, String>, req: List<String> = ps.map { it.first }): JSONObject {
            val o = JSONObject().put("name", name).put("description", desc)
            if (ps.isNotEmpty()) {
                val props = JSONObject()
                for ((n, t, d) in ps) props.put(n, JSONObject().put("type", t).put("description", d))
                o.put("parameters", JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(req)))
            }
            return o
        }
        fun s(n: String, d: String) = Triple(n, "string", d)
        return JSONArray()
            .put(f("web_search", "Search the internet for fresh information.", s("query", "search query in the best language for the topic"), Triple("news", "boolean", "true for news and recent events"), req = listOf("query")))
            .put(f("read_page", "Read the text of a web page (e.g. a link from web_search results) when the snippets are not enough.", s("url", "page URL")))
            .put(f("open_app", "Open an installed app.", s("package", "package name from the installed apps list"), Triple("fresh", "boolean", "film apps start clean by default; false = return to the page the user left (only when the user asks to go on with what is open there)"), req = listOf("package")))
            .put(f("youtube_play", "Find and immediately play a clip, song, music mix, trailer, blogger video or stream on YouTube (in the TV's YouTube app). Not for films, series or anime when a film/anime app is installed.", s("query", "what to search on YouTube")))
            .put(f("youtube_search", "Open YouTube search results for a query (when the user wants to choose).", s("query", "search query")))
            .put(f("tv_channel", "Play a live TV channel from the launcher's channel list.", s("name", "channel name, any language")))
            .put(f("app_search", "Search inside any installed app that supports system search (films, shows, music, channels...). open_app tells whether the app has_search.", s("package", "package name"), s("query", "what to search")))
            .put(f("open_link", "Open a link or deep link (https://... or app scheme) in a specific app or the default one.", s("url", "URL"), s("package", "optional package name"), req = listOf("url")))
            .put(f("screen", "Read what is on the TV screen now: texts, buttons, fields of the app in front."))
            .put(f("click", "Click a button or item on the screen by its visible text.", s("text", "visible text or part of it")))
            .put(f("do_steps", "Several screen actions in one call (faster than one by one), when you already know them from the screen: one per line, \"click: <text>\", \"key: down|up|left|right|ok|back\", \"type: <text>\", \"submit: <text>\" (types and presses search). Stops at the first failure and returns the screen.", s("steps", "the lines")))
            .put(f("type_text", "Type text into the focused or first text field on screen.", s("text", "text"), Triple("submit", "boolean", "press Enter/search after typing"), req = listOf("text")))
            .put(f("key", "Press a remote key. Arrows and ok move focus and press the focused item (returns the screen after).", s("name", "one of: up, down, left, right, ok, menu, back, home, play_pause, next, previous, stop, volume_up, volume_down, mute")))
            .put(f("set_volume", "Set the TV volume.", Triple("percent", "integer", "0-100")))
            .put(f("open_url", "Open a link. If an installed app opens links of that site itself (a video or title page of its own site), the link opens in that app, else in the browser.", s("url", "full URL")))
            .put(f("app_theme", "Switch the system dark/light theme for all apps.", Triple("dark", "boolean", "true = dark, false = light")))
            .put(f("remember_watch", "Remember what was just started playing, so later you can continue the series where the user is.", s("title", "title as the user calls it"), s("app", "app label"), s("season", "season number or empty"), s("episode", "episode number or empty"), s("voice", "the voice-over / translation that was chosen, or empty"), req = listOf("title", "app")))
            .put(f("set_weather_city", "Change the launcher weather city (any city in the world). Also moves the clock to its time zone.", s("city", "city name, any language")))
            .put(f("scroll", "Scroll the list or page on screen (a long page, a web page inside an app: the player or more items are further down). Returns the new screen.", Triple("pages", "integer", "pages to scroll: positive = down, negative = up")))
            .put(f("seek", "Rewind or fast-forward the video playing now: by seconds (seconds, negative = back) or to a time (to, like 1:20:00 or 45:30 or 0:00).", Triple("seconds", "integer", "relative jump in seconds, e.g. 600 or -30"), s("to", "absolute time h:mm:ss or m:ss"), req = emptyList()))
            .put(f("set_quality_preference", "Remember the video quality to choose from now on (in every app).", s("quality", "max, 2160p, 1440p, 1080p, 720p, 480p or 360p")))
            .put(f("remember_app_tip", "Save a short note about how an app works, for next time (e.g. 'search is the magnifier in the left menu', 'seasons: dropdown under the title', 'voice-over = Audio & Subtitles in the player').", s("package", "app package"), s("tip", "one short sentence")))
            .put(f("set_wallpaper", "Change the launcher wallpaper.", s("name", "one of: " + THEMES.joinToString(", ") { it.name })))
    }

    private fun ok(msg: String = "done") = JSONObject().put("result", msg)
    private fun err(msg: String) = JSONObject().put("error", msg)

    // the actions of this request since the last open_app: saved as the app's fast path when a film starts playing
    private val trace = mutableListOf<String>(); private var tracePkg: String? = null
    fun call(name: String, a: JSONObject): JSONObject {
        val r = call0(name, a)
        // a film player with hidden controls has almost no texts: models took it for an empty page and pressed back
        val scr = r.optString("screen")
        if (scr.isNotEmpty() && !scr.startsWith("App: " + ctx.packageName) && "no window" !in scr && trace.any { it.startsWith("click: ") } &&
            scr.lines().count { it.isNotBlank() } in 1..2 && "[button]" !in scr && "[field]" !in scr)
            r.put("screen", scr.trimEnd() + "\n(No controls on screen: this is the VIDEO PLAYER, the film is starting or playing. Do NOT press back and do not choose another voice-over. Call remember_watch now: it checks the title in the player.)")
        if (!r.has("error")) when (name) {
            "open_app" -> { trace.clear(); tracePkg = apps().firstOrNull { it.first == a.optString("package") }?.first ?: a.optString("package") }
            "click" -> trace += "click: " + a.optString("text")
            "key" -> trace += "key: " + a.optString("name")
            "type_text" -> trace += (if (a.optBoolean("submit")) "submit: " else "type: ") + a.optString("text")
        }
        return r
    }
    private var filmChecks = 0
    /**
     * Is the player really showing the requested title? An app can bring back its old player window with the previous film
     * (HDrezka does after leaving the film with Home). A tap shows the player's title without pausing.
     * Returns what to tell the model when it is another film (the old player is closed then), or null.
     */
    private fun wrongFilm(title: String): String? {
        val g = GlassAccess.inst ?: return null
        fun words(x: String) = x.lowercase().replace('ё', 'е').split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
        if (!g.inPlayer()) return null
        val dm = ctx.resources.displayMetrics
        if (!g.playerBar()) { Thread.sleep(1500); g.gesture(dm.widthPixels / 2f, dm.heightPixels / 2f, null, null, 60); Thread.sleep(1000) }
        if (!g.playerBar()) return null
        // plain texts of the player: the title, a line about the film, the times
        val shown = g.dump().lines().drop(1).filter { !it.startsWith("[") && it.any { c -> c.isLetter() } }.map { it.trim() }
        if (shown.isEmpty()) return null
        val all = words(title) + trace.filter { it.startsWith("click: ") }.takeLast(6).flatMap { words(it.substringAfter(": ")) }.filter { it !in setOf("click", "film", "poster", "фильм", "сериал", "смотреть") }
        val want = all.filter { it.length >= 4 }.ifEmpty { all }.map { it.take(5) }
        if (want.isEmpty() || words(shown.joinToString(" ")).any { w -> want.any { w.startsWith(it) } }) return null
        if (++filmChecks > 2) return "The player still shows ANOTHER film: «${shown.first()}». Do not say that the requested title is playing: tell the user honestly that it did not start."
        android.util.Log.i("GlassAI", "the player shows another film: ${shown.first()}")
        g.leavePlayer()
        // the same presses again (play, voice-over, quality), without asking the model: now a new player opens
        val clicks = trace.filter { it.startsWith("click: ") }.map { it.substringAfter(": ") }
        val from = clicks.indexOfLast { c -> words(c).any { w -> words(title).filter { it.length >= 4 }.any { w.startsWith(it.take(5)) } } }
        if (from >= 0 && from < clicks.size - 1) {
            // the voice-over list may still be open under the player: then the play button is not there and is skipped
            for (c in clicks.drop(from + 1)) { if (!alive()) return null; settleClick(g.dump().also { g.click(c) }, c) }
            val end = System.currentTimeMillis() + 5000
            while (!g.inPlayer() && System.currentTimeMillis() < end) Thread.sleep(300)
            if (g.inPlayer()) return wrongFilm(title)
        }
        if (from < 0) return "The player was showing ANOTHER film: «${shown.first()}», because the page of the requested title was never opened. Call open_app again (it starts clean), search for the title and open it."
        return "The player was showing ANOTHER film: «${shown.first()}» (the app brought back its old player). It is closed now. Call screen, press the play button of the requested title again, choose the voice-over and quality, then call remember_watch again."
    }
    private fun saveRecipe(title: String) {
        val pkg = tracePkg ?: return
        if (trace.any { it.startsWith("key: ") }) return   // it was looking around: not a path worth repeating
        if (trace.size < 2) return
        val typed = trace.filter { it.startsWith("type: ") || it.startsWith("submit: ") }.map { it.substringAfter(": ").trim().lowercase() }.filter { it.isNotEmpty() }
        val steps = trace.map { l ->
            val v = l.substringAfter(": ")
            when {
                l.startsWith("type: ") || l.startsWith("submit: ") -> l.substringBefore(": ") + ": {title}"
                l.startsWith("click: ") && (typed.any { v.lowercase().contains(it) } || v.lowercase().contains(title.lowercase())) -> "click: {title}"
                else -> l
            }
        }.fold(mutableListOf<String>()) { acc, l -> if (acc.lastOrNull() != l || l.startsWith("key")) acc += l; acc }.take(12)
        // the film's page was already open: such a path has no search in it and would start the wrong film next time
        if (steps.none { (it.startsWith("type: ") || it.startsWith("submit: ")) && "{title}" in it }) return
        val pr = AiSession.prefs(); val all = try { JSONObject(pr.getString("app_recipes", "{}")!!) } catch (e: Exception) { JSONObject() }
        all.put(pkg, steps.joinToString("\n")); pr.edit().putString("app_recipes", all.toString()).apply()
        android.util.Log.i("GlassAI", "fast path saved for $pkg: ${steps.joinToString(" | ")}")
    }
    private fun recipes(): String {
        val all = try { JSONObject(AiSession.prefs().getString("app_recipes", "{}")!!) } catch (e: Exception) { return "" }
        all.keys().asSequence().toList().forEach { if ("{title}" !in all.optString(it) || "key: " in all.optString(it)) all.remove(it) }   // saved by older versions
        val inst = apps().map { it.first }.toSet()
        val sb = StringBuilder()
        for (k in all.keys()) if (k in inst) sb.append("\n").append(label(k)).append(" (").append(k).append("):\n").append(all.optString(k))
        return if (sb.isEmpty()) "" else "\nFAST PATH: steps that played a title in these apps last time. Right after open_app run them as ONE do_steps call " +
            "(put the requested title in place of {title}; a click on a season, episode or voice-over of the old title must be adapted or left out), then check the screen and continue only if needed:" + sb
    }
    private fun call0(name: String, a: JSONObject): JSONObject {
        if (!alive()) return err("cancelled: the user asked something new")
        return when (name) {
            "web_search" -> JSONObject().put("results", Gemini.webSearch(a.optString("query"), a.optBoolean("news")).ifEmpty { "nothing found" })
                .also { if (++searches >= 3) it.put("note", "Search limit reached. Answer now from what you have; if the exact figure is missing, say what you found.") }
            "read_page" -> JSONObject().put("text", Gemini.pageText(a.optString("url"), null, 4000).ifEmpty { "empty page" })
            "open_app" -> {
                val want = a.optString("package")
                if (want == ctx.packageName || want.equals("glass", true)) { start(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)); return ok("launcher home screen") }
                val p = apps().firstOrNull { it.first == want }?.first ?: apps().firstOrNull { it.second.equals(want, true) || want.lowercase() in it.second.lowercase() }?.first
                    ?: return err("not installed: $want")
                val i = pm.getLeanbackLaunchIntentForPackage(p) ?: pm.getLaunchIntentForPackage(p) ?: return err("cannot launch $p")
                // a film app comes back on the page of the last film and the next title gets lost there: start it clean
                val name = p + " " + label(p).lowercase()
                val clean = a.optBoolean("fresh", true) && GlassAccess.mayRun(p) && (FILM_APP.containsMatchIn(name) || ANIME_APP.containsMatchIn(name))
                leave()
                if (!clean || GlassAccess.inst?.restartApp(p) != true) { start(i); leaveAndSettle() }
                ok("opened ${label(p)}").put("has_search", searchActivity(p) != null).put("screen", GlassAccess.inst?.dump() ?: "")
            }
            "youtube_play" -> {
                val q = a.optString("query")
                val (id, title) = ytFirst(q) ?: return err("no video found for $q")
                start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$id")).also { i -> ytPkg()?.let { i.setPackage(it) } })
                ok("playing: $title")
            }
            "youtube_search" -> {
                val q = a.optString("query")
                start(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(q))).also { i -> ytPkg()?.let { i.setPackage(it) } })
                ok("search opened")
            }
            "tv_channel" -> channel(a.optString("name"))
            "app_search" -> {
                val p = a.optString("package"); val q = a.optString("query")
                val act = searchActivity(p) ?: return err("this app has no search entry point: open it and use its search field (screen, click, type_text with submit)")
                start(Intent(Intent.ACTION_SEARCH).setClassName(act.packageName, act.name).putExtra(android.app.SearchManager.QUERY, q).putExtra("query", q)); leaveAndSettle()
                ok("searched $q in ${label(p)}").put("screen", GlassAccess.inst?.dump() ?: "")
            }
            "open_link" -> {
                val i = Intent(Intent.ACTION_VIEW, Uri.parse(a.optString("url")))
                a.optString("package").takeIf { it.isNotBlank() }?.let { i.setPackage(it) }
                if (pm.queryIntentActivities(i, 0).isEmpty()) return err("no app handles this link")
                start(i); leaveAndSettle(); ok("opened").put("screen", GlassAccess.inst?.dump() ?: "")
            }
            "screen" -> { leaveAndSettle(); GlassAccess.inst?.dump()?.let { JSONObject().put("screen", it) } ?: err("screen reader service is off") }
            "click" -> { leaveAndSettle(); val before = GlassAccess.inst?.dump() ?: ""; val r = GlassAccess.inst?.click(a.optString("text")) ?: return err("screen reader service is off"); val ok = r.startsWith("clicked") || r.startsWith("tapped"); (if (ok) ok(r) else err(r)).put("screen", if (ok) settleClick(before, a.optString("text")) else before) }
            "do_steps" -> steps(a.optString("steps"))
            "type_text" -> { leaveAndSettle(); val before = GlassAccess.inst?.dump() ?: ""; val r = GlassAccess.inst?.type(a.optString("text"), a.optBoolean("submit")) ?: return err("screen reader service is off"); (if (r == "typed") ok(r) else err(r)).put("screen", settle(before, if (a.optBoolean("submit")) 3000 else 600)) }
            "key" -> key(a.optString("name"), a.optBoolean("quick"))
            "set_volume" -> {
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, (max * a.optInt("percent").coerceIn(0, 100) / 100f).roundToInt(), AudioManager.FLAG_SHOW_UI)
                ok()
            }
            "open_url" -> {
                val i = Intent(Intent.ACTION_VIEW, Uri.parse(a.optString("url")))
                // a link that an installed app opens itself (its own site: a film page, a video) goes to that app, not the browser
                val browsers = pm.queryIntentActivities(Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com/")), 0).map { it.activityInfo.packageName }.toSet()
                val app = pm.queryIntentActivities(i, 0).map { it.activityInfo.packageName }.firstOrNull { it !in browsers && it != ctx.packageName }
                if (app != null) { i.setPackage(app); start(i); leaveAndSettle(); return JSONObject().put("result", "opened in ${label(app)}").put("screen", GlassAccess.inst?.dump() ?: "") }
                if (installed("com.phlox.tvwebbrowser")) i.setPackage("com.phlox.tvwebbrowser")
                start(i); ok()
            }
            "remember_watch" -> wrongFilm(a.optString("title"))?.let { err(it) } ?: rememberWatch(a).also { if (!it.has("error")) try { saveRecipe(a.optString("title")) } catch (e: Exception) { } }
            "remember_app_tip" -> {
                val pkg = a.optString("package").trim(); val tip = a.optString("tip").trim().take(200)
                if (pkg.isEmpty() || tip.isEmpty()) return err("package and tip needed")
                val p = AiSession.prefs(); val all = try { JSONObject(p.getString("app_tips", "{}")!!) } catch (e: Exception) { JSONObject() }
                val arr = all.optJSONArray(pkg) ?: JSONArray()
                val list = (0 until arr.length()).map { arr.getString(it) }.filter { !it.equals(tip, true) } + tip
                all.put(pkg, JSONArray(list.takeLast(6))); p.edit().putString("app_tips", all.toString()).apply()
                ok("noted")
            }
            "scroll" -> { val r = GlassAccess.inst?.scroll(a.optInt("pages", 1).let { if (it == 0) 1 else it }) ?: return err("screen reader service is off")
                Thread.sleep(500); JSONObject().put("result", r).put("screen", GlassAccess.inst?.dump() ?: "") }
            "seek" -> {
                leaveAndSettle()
                val to = a.optString("to").trim().takeIf { it.isNotEmpty() }?.split(':')?.mapNotNull { it.trim().toIntOrNull() }?.fold(0) { acc, v -> acc * 60 + v }
                val rel = if (a.has("seconds")) a.optInt("seconds") else null
                if (to == null && rel == null) return err("give seconds or to")
                val r = GlassAccess.inst?.seek(rel, to) ?: return err("screen reader service is off")
                (if (r.startsWith("moved") || r == "already there") ok(r) else err(r)).put("screen", GlassAccess.inst?.dump() ?: "")
            }
            "set_quality_preference" -> { val q = a.optString("quality").trim().lowercase().ifEmpty { "max" }; AiSession.prefs().edit().putString("ai_quality", q).apply(); ok("quality preference: $q") }
            "set_weather_city" -> setCity(a.optString("city"))
            "set_wallpaper" -> {
                val n = a.optString("name").trim()
                val i = THEMES.indexOfFirst { it.name.equals(n, true) }.takeIf { it >= 0 } ?: THEMES.indexOfFirst { En.t(it.name).equals(n, true) }
                if (i < 0) err("unknown wallpaper: $n") else { AiSession.prefs().edit().putInt("theme", i).remove("wall_img").apply(); ok("wallpaper ${THEMES[i].name}: the home screen shows it when the user returns there") }
            }
            "app_theme" -> {
                val dark = a.optBoolean("dark")
                if (Shell.run(ctx, "cmd uimode night " + if (dark) "yes" else "no") == null) err("not available")
                else { AiSession.prefs().edit().putInt("sys_night", if (dark) 1 else 0).apply(); ok() }
            }
            else -> err("unknown function")
        }
    }

    /** Weather city by name (Open-Meteo geocoding), and the system time zone with it when the clock follows the city. */
    private fun setCity(q: String): JSONObject {
        if (q.isBlank()) return err("no city")
        val j = try {
            val c = URL("https://geocoding-api.open-meteo.com/v1/search?count=1&format=json&language=ru&name=" + Uri.encode(q.trim())).openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 8000
            JSONObject(c.inputStream.bufferedReader().readText()).optJSONArray("results")?.optJSONObject(0)
        } catch (e: Exception) { return err("weather service not reachable") } ?: return err("city not found: $q. Try again with the name written in the local language and alphabet (e.g. Київ, Львів, München)")
        val p = AiSession.prefs()
        p.edit().putString("city_name", j.optString("name")).putString("city_lat", j.getDouble("latitude").toString()).putString("city_lon", j.getDouble("longitude").toString()).apply()
        var tz = j.optString("timezone")
        if (tz !in java.util.TimeZone.getAvailableIDs()) tz = mapOf("Europe/Kyiv" to "Europe/Kiev")[tz] ?: tz
        var tzNote = ""
        if (p.getBoolean("tz_auto", true) && Regex("[A-Za-z][A-Za-z0-9_+\\-/]{1,40}").matches(tz) && tz in java.util.TimeZone.getAvailableIDs() && java.util.TimeZone.getDefault().id != tz)
            tzNote = if (Shell.run(ctx, "service call alarm 3 s16 $tz") != null) ", clock time zone $tz" else ""
        return ok("weather city ${j.optString("name")}, ${j.optString("country")}$tzNote")
    }

    private fun installed(p: String) = try { pm.getApplicationInfo(p, 0).enabled } catch (e: Exception) { false }
    private fun ytPkg() = listOf("org.smarttube.stable", "org.smarttube.beta", "com.teamsmart.videomanager.tv", "com.liskovsoft.smarttubetv.beta", "com.liskovsoft.smarttubetv", "com.google.android.youtube.tv").firstOrNull { installed(it) }

    /** Opens something new: the app comes up first, then the overlay goes (no flash of the app behind). */
    private fun start(i: Intent) {
        if (!alive()) return
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val l = CountDownLatch(1)
        ui.post { try { ctx.startActivity(i) } catch (e: Exception) { }; l.countDown() }
        l.await(2, TimeUnit.SECONDS)
        launchedAt = System.currentTimeMillis()
        Thread.sleep(250); leave()
    }
    private fun leave() {
        if (AiSession.panel == null) return
        val l = CountDownLatch(1)
        ui.post { AiSession.panel?.leave(); AiSession.panel = null; l.countDown() }
        l.await(2, TimeUnit.SECONDS); Thread.sleep(250)
    }
    /** Before reading the screen: no overlay on top, and an app that was just opened has had time to draw. */
    private fun leaveAndSettle() {
        leave()
        // an app that was just opened: wait until its screen has content and stops changing (not a fixed pause)
        val until = launchedAt + 5000
        var last = ""; var stable = 0
        while (System.currentTimeMillis() < until) {
            val d = GlassAccess.inst?.dump() ?: return
            if (d.lines().size > 4 && !d.startsWith("App: " + ctx.packageName) && d == last) { if (++stable >= 2) return } else stable = 0
            last = d; Thread.sleep(150)
        }
    }

    /** The screen after an action: as soon as it has changed and stayed the same for a moment (max [max] ms). */
    /** After a click: weak boxes open the next page slowly, and a focus change alone looks like "done".
     *  While the clicked item is still on screen, keep waiting (up to 6 s) for the page to change. */
    private fun settleClick(before: String, target: String): String {
        var d = settle(before, 2500)
        val key = target.trim()
        val t0 = System.currentTimeMillis()
        while (key.length > 2 && d.contains(key) && System.currentTimeMillis() - t0 < 3500) d = settle(d, 1200)
        return d
    }

    private fun settle(before: String, max: Long): String {
        val t0 = System.currentTimeMillis(); var last = before; var stable = 0
        while (System.currentTimeMillis() - t0 < max) {
            Thread.sleep(120)
            val d = GlassAccess.inst?.dump() ?: return ""
            if (d != before && d == last) { if (++stable >= 2) return d } else stable = 0
            last = d
        }
        return last
    }

    /** Several actions in one go (one model round instead of many): lines "click: text", "key: down", "type: text", "submit: text". Stops at the first failure. */
    private fun steps(script: String): JSONObject {
        val log = JSONArray(); var last = JSONObject()
        for (line in script.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(12)) {
            val verb = line.substringBefore(':').trim().lowercase(); val arg = line.substringAfter(':', "").trim()
            last = when (verb) {
                "click" -> call("click", JSONObject().put("text", arg))
                "key", "press" -> call("key", JSONObject().put("name", arg))
                "type", "type_text", "text" -> call("type_text", JSONObject().put("text", arg))
                "submit", "search" -> if (arg.isEmpty() || arg == "true") call("key", JSONObject().put("name", "ok")) else call("type_text", JSONObject().put("text", arg).put("submit", true))
                else -> err("unknown step: $line")
            }
            log.put(line + " -> " + (last.optString("result").ifEmpty { last.optString("error") }))
            if (last.has("error")) break
        }
        return JSONObject().put("steps", log).put("screen", last.optString("screen").ifEmpty { GlassAccess.inst?.dump() ?: "" })
    }

    private fun key(n: String, quick: Boolean = false): JSONObject {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        fun media(code: Int) { am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code)) }
        when (n.lowercase()) {
            "up", "down", "left", "right", "ok", "menu" -> {
                leaveAndSettle()
                val code = mapOf("up" to 19, "down" to 20, "left" to 21, "right" to 22, "ok" to 23, "menu" to 82)[n.lowercase()]!!
                // an on-screen keyboard would take these keys (ok types a letter): close it first
                if (GlassAccess.inst?.keyboardShown() == true) { GlassAccess.inst?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); Thread.sleep(400) }
                val before = if (quick) "" else GlassAccess.inst?.dump() ?: ""
                if (!Shell.key(ctx, code) && GlassAccess.inst?.keyNoAdb(code) != true) return err("key press is not available")
                if (quick) return ok()
                return JSONObject().put("result", "pressed").put("screen", settle(before, if (code == 23) 2500 else 1000))
            }
            "back" -> { leave(); GlassAccess.inst?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) ?: return err("screen reader service is off") }
            // not the Home key: on this TV Home over the launcher switches to the TV input ("no signal")
            "home" -> start(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            "play_pause", "play", "pause" -> media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "next" -> media(KeyEvent.KEYCODE_MEDIA_NEXT)
            "previous" -> media(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "stop" -> media(KeyEvent.KEYCODE_MEDIA_STOP)
            "volume_up" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "volume_down" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            "mute" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
            else -> return err("unknown key $n")
        }
        return ok()
    }

    private fun channel(name: String): JSONObject {
        val list = Channels.list.ifEmpty { Channels.cached(ctx, anyAge = true) ?: emptyList() }
        if (list.isEmpty()) return err("the channel list is not loaded yet: ask the user to open 'ТВ-каналы' once")
        val w = skel(name.replace(Regex("(?i)\\b(канал|телеканал|channel|hd)\\b"), ""))
        val ranked = list.indices.map { it to similarity(w, skel(it.let { i -> list[i].name }.replace(Regex("(?i)\\bhd\\b"), ""))) }
            .sortedWith(compareByDescending<Pair<Int, Double>> { it.second }.thenBy { if (Channels.isFav(ctx, list[it.first])) 0 else 1 })
        val best = ranked.firstOrNull()
        if (best == null || best.second < 0.8)
            return err("no channel matches '$name' among the working channels. Closest: " + ranked.take(8).joinToString(", ") { list[it.first].name } +
                ". Call tv_channel again only if one of them is clearly the SAME channel written differently (not just a similar word); otherwise tell the user this channel is not available right now and name 2-3 close ones.")
        val hit = best.first
        Channels.list = list; Channels.playing = list
        start(Intent(ctx, LiveTvActivity::class.java).putExtra("idx", hit))
        return ok("playing ${list[hit].name}")
    }

    /** First video of a YouTube search (id, title). */
    private fun ytFirst(q: String): Pair<String, String>? = try {
        val c = URL("https://www.youtube.com/results?search_query=" + Uri.encode(q) + "&hl=ru").openConnection() as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 9000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124 Safari/537.36")
        c.setRequestProperty("Accept-Language", "ru,uk;q=0.9,en;q=0.8")
        val h = c.inputStream.bufferedReader().readText()
        val m = Regex("\"videoRenderer\":\\{\"videoId\":\"([A-Za-z0-9_-]{11})\".{0,800}?\"title\":\\{\"runs\":\\[\\{\"text\":\"(.*?)\"", RegexOption.DOT_MATCHES_ALL).find(h)
        if (m != null) m.groupValues[1] to m.groupValues[2]
        else Regex("\"videoId\":\"([A-Za-z0-9_-]{11})\"").find(h)?.let { it.groupValues[1] to q }
    } catch (e: Exception) { null }
}

/**
 * Accessibility service: owns the remote's mic key everywhere.
 * Text field focused in any app -> voice typing into it. Otherwise -> the assistant overlay over the current app.
 * Also the assistant's eyes and hands in other apps (screen, click, type).
 */
class GlassAccess : AccessibilityService() {
    companion object {
        @Volatile var inst: GlassAccess? = null; @Volatile private var watching = false
        const val OLD_LAUNCHER = "com.cvte.tv.launcher.space"
        /** Set when the user opens the stock launcher on purpose; cleared when another app comes up. */
        @Volatile var oldAllowed = false
        /** Every other home screen on this TV (the firmware's launcher; CVTE: com.cvte.tv.launcher.space), found once. */
        @Volatile private var stock: Set<String>? = null
        @Volatile var connects = 0
        /** Apps that have been on screen since Glass started. */
        val seen: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        private val bornAt = android.os.SystemClock.elapsedRealtime()
        /** The app may be in memory: it was on screen, or Glass itself started long after the boot (an update) and cannot know. */
        fun mayRun(p: String) = p in seen || bornAt > 5 * 60_000
        @Volatile var lifeLog = ""
        fun stockLaunchers(ctx: Context): Set<String> = stock ?: ctx.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0).map { it.activityInfo.packageName }
            .filter { it != ctx.packageName && listOf("settings", "provision", "setup", "wizard", "fallback").none { w -> it.contains(w, true) } }.toSet().also { stock = it }
    }
    private val ui = Handler(Looper.getMainLooper())
    @Volatile var lastPkg: String? = null; private set
    private var dictating = false
    private val dictRec = VoiceRec({ }, { wav -> ui.post { dictated(wav) } })
    private var dictNode: AccessibilityNodeInfo? = null

    override fun onServiceConnected() {
        connects++; lifeLog = (lifeLog + " connect@" + android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis())).takeLast(300)
        inst = this
        try { AiSession.init(this) } catch (e: Throwable) { lifeLog += " init:" + e }
        try { Power.keepUsbAwake(this) } catch (e: Exception) { }
        // key filtering only once we are really connected: a service that is switched on but never connected
        // (some TV boxes after a reboot) with this flag in its XML made the system hold the remote's keys
        try { serviceInfo = serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS } } catch (e: Exception) { }
        if (!watching) { watching = true; Shell.watchMicKey(applicationContext) { down -> ui.post { inst?.let { if (down) it.micDown() else it.micUp() } } } }
        // phone control must answer even when the launcher screen was never opened (after an update, a reboot into an app)
        try { if (getSystemService(android.os.UserManager::class.java).isUserUnlocked) { Remote.start(applicationContext); Help.check(applicationContext) } } catch (e: Exception) { }
        // after an update or a restart of this service the stock launcher may already be on screen: no new window event comes, so check once
        ui.postDelayed({ try {
            val p = rootInActiveWindow?.packageName?.toString() ?: return@postDelayed
            val glassMode = getSharedPreferences("glass", MODE_PRIVATE).getString("launcher_mode", "glass") != "stock"
            if (glassMode && !oldAllowed && p in stockLaunchers(this)) {
                android.util.Log.i("GlassAI", "stock launcher on screen at connect, back to Glass")
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
        } catch (e: Exception) { } }, 2500)
    }
    override fun onDestroy() { lifeLog = (lifeLog + " destroy@" + android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis())).takeLast(300); if (inst === this) inst = null; hideBubble(); super.onDestroy() }
    override fun onUnbind(i: Intent?): Boolean { lifeLog += " unbind"; return super.onUnbind(i) }
    override fun onInterrupt() {}

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val p = e.packageName?.toString() ?: return
        val cls = e.className?.toString() ?: ""
        // the system asks which home app to use (no default saved, e.g. after a reboot on TV boxes): Glass, "Always"
        if (p == "android" && cls.contains("Resolver") && !Installer.isHome(this)) { ui.postDelayed({ pickGlassHome(0) }, 600); return }
        if (cls == AssistActivity::class.java.name || p == "com.android.systemui" || cls.startsWith("android.widget") || cls.startsWith("android.app.Dialog")) return
        if (p.contains("keyboard") || p.contains("inputmethod")) return
        // CVTE firmware turns Google Play services back on whenever the TV input is left ("cvte enable com.google.android.gms"): off again right after
        if (lastPkg == "com.cvte.tv.setting" && p != lastPkg) ui.postDelayed({ thread { KeepOff.enforce(this, force = true) } }, 2500)
        // the stock launcher must not come up by itself (after a reboot, a firmware service, a crash...):
        // only when opened on purpose from our menu or from Activity Launcher. It stays installed and enabled as the safety net.
        if (p in stockLaunchers(this)) {
            if (!oldAllowed && lastPkg != "de.szalkowski.activitylauncher") {
                android.util.Log.i("GlassAI", "stock launcher came up by itself, back to Glass")
                ui.postDelayed({ try { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) } catch (x: Exception) { } }, 150)
                ui.postDelayed({ thread { LauncherMode.stopStock(this) } }, 1500)   // and out of memory
                return
            }
        } else oldAllowed = false
        lastPkg = p; seen.add(p)
    }

    private fun pickGlassHome(step: Int) {
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != "android") return
        fun find(vararg t: String) = t.asSequence().flatMap { (root.findAccessibilityNodeInfosByText(it) ?: emptyList()).asSequence() }
            .firstOrNull()?.let { n -> var x: AccessibilityNodeInfo? = n; while (x != null && !x.isClickable) x = x.parent; x }
        val always = find("Всегда", "ВСЕГДА", "Always", "ALWAYS", "Завжди", "ЗАВЖДИ")
        if (step == 0) {
            val g = find("Glass") ?: return
            g.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            android.util.Log.i("Glass", "home chooser: picked Glass")
            ui.postDelayed({ pickGlassHome(1) }, 700)
        } else if (always != null && always.isEnabled) {
            always.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            android.util.Log.i("Glass", "home chooser: Always")
        } else if (step < 4) ui.postDelayed({ pickGlassHome(step + 1) }, 500)
    }

    private var homeTaken = false
    override fun onKeyEvent(e: KeyEvent): Boolean {
        // screen switched off from the phone: any remote key turns it back on (and does nothing else)
        if (Power.softOff) { if (e.action == KeyEvent.ACTION_UP) kotlin.concurrent.thread { Power.on(this) }; return true }
        // boxes whose firmware keeps its own launcher as the home app: take the Home key before the system does,
        // otherwise the old launcher shows up for a moment before the guard brings Glass back
        if (e.keyCode == KeyEvent.KEYCODE_HOME) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                homeTaken = try { !LauncherMode.isStock(this) && !Installer.isHome(this) } catch (x: Exception) { false }
                if (homeTaken) try {
                    lifeLog = (lifeLog + " home@" + android.text.format.DateFormat.format("HH:mm:ss", System.currentTimeMillis())).takeLast(300)
                    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                } catch (x: Exception) { homeTaken = false }
            }
            return homeTaken
        }
        if (e.keyCode != KeyEvent.KEYCODE_VOICE_ASSIST && e.keyCode != KeyEvent.KEYCODE_ASSIST) return false
        // on TVs where the mic key reaches apps: hold-to-talk from here (the kernel watcher may report the same press)
        val now = System.currentTimeMillis()
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0 && now - downAt > 1000) ui.post { micDown() }
        if (e.action == KeyEvent.ACTION_UP && now - lastUp > 1000) ui.post { micUp() }
        return true
    }

    private fun onMic() {
        if (dictating) { dictRec.stop(); return }
        if (AiSession.panel != null) { AiSession.mic(); return }
        val f = focusedField()
        android.util.Log.i("GlassAI", "mic: field=${f?.className} in ${f?.packageName}, fg=$lastPkg")
        if (f != null) { dictate(f); return }
        AiSession.stopVoice()
        startActivity(Intent(this, AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("listen", true).putExtra("fg", lastPkg))
    }


    // ---------- hold-to-talk (the mic key read from the kernel, see Shell.watchMicKey) ----------
    @Volatile private var downAt = 0L
    @Volatile private var stopPress = false
    @Volatile private var lastUp = 0L
    @Volatile private var holdUntil = 0L
    @Volatile var holdField = false; private set
    /** The firmware's own mic intent (sent on release) belongs to a press we already handled. */
    fun inHold() = System.currentTimeMillis() < holdUntil

    /** First press of the current hold: many RF remotes repeat press/release pairs while the key is held. */
    @Volatile private var pressStart = 0L
    @Volatile private var repeats = 0
    private val releaseRun = Runnable { release() }

    private fun micDown() {
        val t = System.currentTimeMillis()
        if (lastUp < downAt && t - downAt < 1000) return   // the same press reported twice (kernel + key event)
        // a press right after a release is the same hold (auto-repeat), not a new press
        if (pressStart > 0 && lastUp >= downAt && t - lastUp < 700) { downAt = t; repeats++; holdUntil = t + 60_000; ui.removeCallbacks(releaseRun); return }
        downAt = t; pressStart = t; repeats = 0; holdUntil = downAt + 60_000
        stopPress = dictating || (AiSession.panel != null && AiSession.listening)
        if (dictating) { holdField = true; dictRec.stop(); return }
        if (AiSession.panel != null) { holdField = false; AiSession.holdStart(); return }
        val f = focusedField()
        android.util.Log.i("GlassAI", "mic down: field=${f?.className} in ${f?.packageName}, fg=$lastPkg")
        if (f != null) { holdField = true; dictRec.holdMode = true; dictate(f); return }
        holdField = false
        AiSession.holdStart()
        startActivity(Intent(this, AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("fg", lastPkg ?: currentApp()))
    }
    private fun micUp() {
        val now = System.currentTimeMillis()
        if (lastUp > downAt) return   // release already handled
        lastUp = now
        // decide 0.7 s later: another press by then means the key is still held (auto-repeat)
        ui.removeCallbacks(releaseRun); ui.postDelayed(releaseRun, 700)
    }
    /** The key is really released: a short single press keeps listening until a pause, a hold stops now. */
    private fun release() {
        val start = pressStart; pressStart = 0
        holdUntil = System.currentTimeMillis() + 2500
        val tap = repeats == 0 && lastUp - start < 300
        android.util.Log.i("GlassAI", "mic release: tap=$tap repeats=$repeats held=${lastUp - start} ms")
        if (stopPress) { stopPress = false; return }   // this press only stopped the recording
        if (dictating) { if (tap) dictRec.holdMode = false else dictRec.stop(); return }
        AiSession.holdEnd(tap)
    }
    /** Mic key while no assistant is open: true if it went to voice typing (a field is focused, or typing is in progress). */
    fun micForField(): Boolean {
        if (dictating) { dictRec.stop(); return true }
        val f = focusedField() ?: return false
        android.util.Log.i("GlassAI", "mic -> voice typing into ${f.className} of ${f.packageName}")
        dictRec.holdMode = false; dictate(f); return true
    }

    /** A text field that has input focus, in any window (the keyboard is a window of its own). */
    private fun focusedField(): AccessibilityNodeInfo? {
        val f = try { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) } catch (e: Exception) { null }
        if (f != null && (f.isEditable || f.className?.toString()?.contains("EditText") == true)) return f
        fun walk(x: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (x == null) return null
            if (x.isFocused && x.isEditable) return x
            for (i in 0 until x.childCount) walk(x.getChild(i))?.let { return it }
            return null
        }
        val roots = try { windows.mapNotNull { it.root } } catch (e: Exception) { emptyList() } + listOfNotNull(rootInActiveWindow)
        for (r in roots) walk(r)?.let { return it }
        return null
    }

    // ---------- voice typing ----------
    private fun dictate(node: AccessibilityNodeInfo) {
        AiSession.stopVoice()
        dictating = true; dictNode = node
        bubble(AiSession.L("🎤 Говорите…", "🎤 Говоріть…"), 0)
        dictRec.start()
    }
    private fun dictated(wav: ByteArray?) {
        dictating = false
        val node = dictNode; dictNode = null
        if (wav == null || node == null) { bubble(AiSession.L("Не расслышал", "Не розчув"), 1500); return }
        bubble(AiSession.L("Распознаю…", "Розпізнаю…"), 0)
        val p = AiSession.prefs(); val k = p.getString("gemini_key", "")?.trim().orEmpty()
        thread {
            val t = try { Gemini.transcribe(p, k, wav) } catch (e: Exception) { "" }
            ui.post {
                if (t.isBlank()) { bubble(AiSession.L("Не расслышал", "Не розчув"), 1500); return@post }
                node.refresh()
                setText(node, t, true)
                bubble(t, 1800)
            }
        }
    }
    private fun listAppeared(was: Int): Boolean {
        val end = System.currentTimeMillis() + 3000
        while (System.currentTimeMillis() < end) { Thread.sleep(250); if (dump().lines().count { it.startsWith("[button]") || it.startsWith("[item]") } > was + 1) return true }
        return false
    }
    private fun setText(n: AccessibilityNodeInfo, t: String, submit: Boolean): Boolean {
        val was = if (submit && android.os.Build.VERSION.SDK_INT < 30) dump().lines().count { it.startsWith("[button]") || it.startsWith("[item]") } else 0
        val ok = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, t) })
        if (ok) n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, t.length); putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, t.length) })
        if (ok && submit) {
            if (android.os.Build.VERSION.SDK_INT >= 30) n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            // many apps search while the text changes: then there is nothing to press
            else if (!Shell.available(this)) { if (Looper.myLooper() == Looper.getMainLooper() || !listAppeared(was)) { n.refresh(); keyNoAdb(23) } }   // old Android without adb: the search button next to the field
        }
        return ok
    }

    // ---------- the assistant's eyes and hands ----------
    /** A blurred picture of the screen under the assistant (Android 11+), so its panel is real glass over any app. */
    fun blurredScreen(done: (Pair<Bitmap, Bitmap>?) -> Unit) {
        if (android.os.Build.VERSION.SDK_INT < 30) { done(null); return }
        try {
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    thread {
                        val out = try {
                            val hw = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)
                            val sw = hw?.copy(Bitmap.Config.ARGB_8888, false); r.hardwareBuffer.close()
                            sw?.let { s -> val soft = LiquidLens.soften(s); s.recycle()
                                soft to Bitmap.createScaledBitmap(soft, maxOf(1, soft.width / 2), maxOf(1, soft.height / 2), true).also { b -> val mb = if (b.isMutable) b else b.copy(Bitmap.Config.ARGB_8888, true); repeat(3) { _ -> Backdrop.boxBlur(mb, 3) } }.let { if (it.isMutable) it else it.copy(Bitmap.Config.ARGB_8888, true) } }
                        } catch (e: Exception) { null }
                        ui.post { done(out) }
                    }
                }
                override fun onFailure(code: Int) { done(null) }
            })
        } catch (e: Exception) { done(null) }
    }

    /** The screen as a bitmap (Android 11+), or null. */
    fun screenshot(done: (Bitmap?) -> Unit) {
        if (android.os.Build.VERSION.SDK_INT < 30) { done(null); return }
        try {
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    val b = try { Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false).also { r.hardwareBuffer.close() } } catch (e: Exception) { null }
                    done(b)
                }
                override fun onFailure(code: Int) { done(null) }
            })
        } catch (e: Exception) { done(null) }
    }

    /** Package of the app window on screen (not ours), read from the windows: lastPkg is empty right after a restart. */
    fun currentApp(): String? = try { appRoots().firstOrNull()?.packageName?.toString()?.takeIf { it != packageName } } catch (e: Exception) { null }
    /** The app on screen now, by name (for the phone remote). */
    fun foreground(): String = (lastPkg ?: currentApp() ?: "").let { p -> try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(p, 0)).toString() } catch (e: Exception) { p } }

    /**
     * Remote keys without adb (TV boxes): arrows move the input focus to the nearest focusable view that way,
     * OK clicks the focused view; in a text field OK presses the search/submit button next to it.
     */
    fun keyNoAdb(code: Int): Boolean {
        val r = android.graphics.Rect(); val q = android.graphics.Rect()
        val all = ArrayList<AccessibilityNodeInfo>()
        // our own screens take a real key event
        if (rootInActiveWindow?.packageName == packageName) OwnKeys.press(code)?.let { return it }
        fun walk(x0: AccessibilityNodeInfo?) { val x = fresh(x0) ?: return; if (x.isVisibleToUser && (x.isFocusable || x.isClickable)) all.add(x); for (i in 0 until x.childCount) walk(x.getChild(i)) }
        appRoots().forEach { walk(it) }
        val f = focusNow()
        // nothing is focused (a video player with hidden buttons): a touch in the middle shows them
        fun middle(): Boolean { val dm = resources.displayMetrics; gesture(dm.widthPixels / 2f, dm.heightPixels / 2f, null, null, 60); return true }
        if (code == 23) {
            if (f == null) return middle()
            if (f.isEditable) {
                f.getBoundsInScreen(r)
                if (android.os.Build.VERSION.SDK_INT >= 30 && f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) return true
                val noWords = listOf("voice", "mic", "clear", "close", "голос", "микрофон", "мікрофон", "очист")   // the voice search button sits next to the field too
                val words = listOf("search", "find", "submit", "go", "поиск", "найти", "искать", "пошук", "знайти")
                val b = all.filter { n -> !n.isEditable && n.isClickable && run {
                    val t = ((n.text ?: "").toString() + " " + (n.contentDescription ?: "") + " " + (n.viewIdResourceName ?: "")).lowercase()
                    words.any { t.contains(it) } && noWords.none { t.contains(it) } } }
                    .minByOrNull { n -> n.getBoundsInScreen(q); kotlin.math.abs(q.centerY() - r.centerY()) * 3 + kotlin.math.abs(q.centerX() - r.right) }
                    ?: return f.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                return b.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            var x: AccessibilityNodeInfo? = f
            while (x != null && !x.isClickable) x = x.parent
            return (x ?: f).performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        // on the player's progress line left and right rewind, like with a remote
        if ((code == 21 || code == 22) && f != null && playerBar() && ((f.className ?: "").contains("SeekBar") || (f.viewIdResourceName ?: "").contains("progress"))) {
            android.util.Log.i("GlassAI", "arrow in the player: " + seek(if (code == 21) -10 else 10, null)); return true
        }
        if (f == null) return all.any { it.isFocusable && it.performAction(AccessibilityNodeInfo.ACTION_FOCUS) } || middle()
        // the app's own idea of "next that way", the same as for a remote; it also knows items just off the screen
        val dir = when (code) { 19 -> View.FOCUS_UP; 20 -> View.FOCUS_DOWN; 21 -> View.FOCUS_LEFT; 22 -> View.FOCUS_RIGHT; else -> return false }
        fun native(): Boolean {
            val from = focusNow() ?: return false
            val to = try { from.focusSearch(dir) } catch (e: Exception) { null } ?: return false
            return to != from && to.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        }
        if (native()) return true
        // at the edge of a list: scroll it and try again
        var sc: AccessibilityNodeInfo? = f.parent
        val act = if (code == 20 || code == 22) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        var depth = 0
        while (sc != null && depth++ < 25) {
            if (sc.isScrollable) {
                val ci = sc.collectionInfo
                val sideways = ci != null && ci.rowCount == 1 && ci.columnCount > 1
                if (sideways == (code == 21 || code == 22) && sc.performAction(act)) { Thread.sleep(350); if (native()) return true; break }
            }
            sc = sc.parent
        }
        // the nearest focusable item by its place on the screen
        f.getBoundsInScreen(r)
        return all.filter { it.isFocusable && it != f }.mapNotNull { n ->
            n.getBoundsInScreen(q)
            val dx = q.centerX() - r.centerX(); val dy = q.centerY() - r.centerY()
            val (main, side) = when (code) { 19 -> -dy to dx; 20 -> dy to dx; 21 -> -dx to dy; else -> dx to dy }
            if (main <= 4) null else n to (main + 2 * kotlin.math.abs(side))
        }.sortedBy { it.second }.take(4).any { it.first.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
    }
    private fun focusNow(): AccessibilityNodeInfo? = try { dropCache(); findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.refresh() } } catch (e: Exception) { null }

    fun keyboardShown() = try { windows.any { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD } } catch (e: Exception) { false }
    /** All visible text under a node, joined (a card: title, episodes, rating). */
    private fun allText(x: AccessibilityNodeInfo?, sb: StringBuilder = StringBuilder(), depth: Int = 0): String {
        if (x == null || depth > 6 || sb.length > 160 || !x.isVisibleToUser) return sb.toString()
        (x.text ?: x.contentDescription)?.toString()?.replace('\n', ' ')?.trim()?.takeIf { it.isNotEmpty() }?.let { if (sb.isNotEmpty()) sb.append(" · "); sb.append(it) }
        for (i in 0 until x.childCount) allText(x.getChild(i), sb, depth + 1)
        return sb.toString()
    }
    private fun clickable(x: AccessibilityNodeInfo) = !x.isEditable && (x.isClickable || x.isCheckable || x.isFocusable)
    /** A card: clickable, with a few texts inside (a focusable list or panel is not one). */
    /** Web content (a site inside an app): its clickable blocks hold whole pages, so they are never folded into one line. */
    private fun inWeb(x: AccessibilityNodeInfo): Boolean {
        var p: AccessibilityNodeInfo? = x; var n = 0
        while (p != null && n++ < 40) { if (p.className?.toString()?.contains("WebView") == true) return true; p = p.parent }
        return false
    }
    private fun card(x: AccessibilityNodeInfo) = x.isClickable && !x.isEditable && x.childCount in 1..12 && !inWeb(x) && !(x.className?.toString().orEmpty().let { "Recycler" in it || "ListView" in it || "ScrollView" in it || "GridView" in it })
    /** An icon button without text: named after its view id ("icon search IB"), so it can be found and clicked. */
    private fun iconName(x: AccessibilityNodeInfo): String? =
        if (!clickable(x)) null else x.viewIdResourceName?.substringAfter(":id/")?.replace('_', ' ')?.trim()?.takeIf { it.isNotEmpty() }?.let { "icon $it" }

    /**
     * Android keeps a copy of the screen's nodes for a service. On some boxes (Android 9) it goes stale: several items
     * "focused" at once, an old page after a click. Forget it before every look at the screen.
     * cacheWay: how it is dropped on this device (shown by remote help "info").
     */
    @Volatile var cacheWay = "?"; private set
    private fun dropCache() {
        if (cacheWay == "refresh") return
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) { clearCache(); cacheWay = "api"; return }
            val k = Class.forName("android.view.accessibility.AccessibilityInteractionClient")
            k.getMethod("clearCache").invoke(k.getMethod("getInstance").invoke(null)); cacheWay = "client"
        } catch (e: Throwable) { cacheWay = "refresh" }   // hidden call not allowed here: every node is re-read instead
    }
    /** The node as it is now; null when it is gone. */
    private fun fresh(x: AccessibilityNodeInfo?): AccessibilityNodeInfo? =
        if (x == null || cacheWay != "refresh") x else if (try { x.refresh() } catch (e: Exception) { false }) x else null

    /** The app windows on screen, topmost first: a dropdown or dialog is its own window above the app (seasons, voice-overs). */
    private fun appRoots(): List<AccessibilityNodeInfo> {
        dropCache()
        val ws = try { windows } catch (e: Exception) { emptyList() }
        val r = ws.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
            .sortedByDescending { it.layer }.mapNotNull { it.root }.filter { it.packageName != packageName }
        return r.ifEmpty { listOfNotNull(rootInActiveWindow) }
    }

    /** A tap (x2 == null) or a swipe on the real screen, from the phone's picture of it. */
    fun gesture(x1: Float, y1: Float, x2: Float?, y2: Float?, ms: Long) {
        val path = android.graphics.Path().apply { moveTo(x1, y1); lineTo(x2 ?: x1, y2 ?: y1) }
        val g = android.accessibilityservice.GestureDescription.Builder().addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, ms.coerceAtLeast(1))).build()
        // some firmwares cancel or refuse accessibility gestures: the same touch through the TV's own adb then
        fun viaShell(why: String) {
            android.util.Log.i("GlassAI", "gesture $why, using adb")
            kotlin.concurrent.thread { Shell.run(this, "input swipe ${x1.toInt()} ${y1.toInt()} ${(x2 ?: x1).toInt()} ${(y2 ?: y1).toInt()} $ms") }
        }
        ui.post { try {
            val sent = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(d: android.accessibilityservice.GestureDescription?) { android.util.Log.i("GlassAI", "gesture completed") }
                override fun onCancelled(d: android.accessibilityservice.GestureDescription?) { viaShell("cancelled") }
            }, null)
            if (!sent) viaShell("refused")
        } catch (e: Exception) { viaShell("failed: ${e.message}") } }
    }

    /** Presses a button of a system dialog (any window type) by one of its labels. */
    fun clickSystem(labels: List<String>): Boolean {
        val roots = (try { windows.mapNotNull { it.root } } catch (e: Exception) { emptyList() }) + listOfNotNull(rootInActiveWindow)
        for (r in roots) for (l in labels) {
            val n = r.findAccessibilityNodeInfosByText(l).firstOrNull { it.isClickable && (it.text?.toString() ?: "").trim().equals(l, true) } ?: continue
            if (n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
        return false
    }

    /** Player seek bar (SeekBar / ExoPlayer DefaultTimeBar): moves by [rel] seconds or to [abs] seconds. */
    fun seek(rel: Int?, abs: Int?): String {
        val roots = appRoots(); if (roots.isEmpty()) return "no window"
        var bar: AccessibilityNodeInfo? = null
        val times = mutableListOf<Int>()
        val tre = Regex("(?<!\\d)(\\d{1,2}):(\\d{2})(?::(\\d{2}))?(?!\\d)")
        fun walk(x: AccessibilityNodeInfo?) {
            if (x == null || !x.isVisibleToUser) return
            val cls = x.className?.toString().orEmpty()
            if (bar == null && (x.rangeInfo != null || "SeekBar" in cls || "TimeBar" in cls)) bar = x
            (x.text ?: x.contentDescription)?.toString()?.let { s -> tre.findAll(s).forEach { m ->
                val (a, b, c) = m.destructured; times += if (c.isNotEmpty()) a.toInt() * 3600 + b.toInt() * 60 + c.toInt() else a.toInt() * 60 + b.toInt() } }
            for (i in 0 until x.childCount) walk(x.getChild(i))
        }
        roots.forEach { walk(it) }
        val b = bar ?: return "no seek bar on screen"
        val dur = times.maxOrNull() ?: 0
        val ri = b.rangeInfo
        val setP = b.actionList.any { it.id == android.R.id.accessibilityActionSetProgress }
        if (ri != null && setP && ri.max > ri.min) {
            val span = ri.max - ri.min
            // units per second: milliseconds when the range matches the duration on screen, else scaled by that duration
            val perSec = when { dur > 0 && kotlin.math.abs(span / 1000f - dur) <= maxOf(5f, dur * 0.05f) -> 1000f; dur > 0 -> span / dur; span > 10000 -> 1000f; else -> 0f }
            if (perSec > 0f) {
                val target = (if (abs != null) ri.min + abs * perSec else ri.current + (rel ?: 0) * perSec).coerceIn(ri.min, ri.max)
                val ok = b.performAction(android.R.id.accessibilityActionSetProgress, android.os.Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, target) })
                val at = ((target - ri.min) / perSec).toInt()
                return if (ok) "moved to %d:%02d:%02d".format(at / 3600, at / 60 % 60, at % 60) + (if (dur > 0) " of %d:%02d:%02d".format(dur / 3600, dur / 60 % 60, dur % 60) else "") else "seek bar did not accept the position"
            }
        }
        // no direct position: step with scroll actions (ExoPlayer's time bar moves 1/20 of the length per step)
        val fwd = if (abs != null) { val cur = if (ri != null && dur > 0 && ri.max > ri.min) ((ri.current - ri.min) / (ri.max - ri.min) * dur).toInt() else 0; abs - cur } else rel ?: 0
        val step = if (dur > 0) maxOf(dur / 20, 5) else 10
        val n = (kotlin.math.abs(fwd) + step / 2) / step
        if (n == 0) return "already there"
        val act = if (fwd > 0) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        var done = 0
        repeat(minOf(n, 40)) { if (b.performAction(act)) done++ }
        return if (done > 0) "moved ${if (fwd > 0) "forward" else "back"} about ${done * step} s ($done steps of $step s)" else "seek bar does not accept seeking"
    }

    /** Scrolls the biggest scrollable view of the app on screen [n] pages (n < 0: back). */
    fun scroll(n: Int): String {
        val all = ArrayList<AccessibilityNodeInfo>()
        fun walk(x: AccessibilityNodeInfo?) { if (x == null) return; if (x.isScrollable) all.add(x); for (i in 0 until x.childCount) walk(x.getChild(i)) }
        appRoots().forEach { walk(it) }
        val r = android.graphics.Rect()
        val before = dump()
        val b = all.maxByOrNull { it.getBoundsInScreen(r); r.width() * r.height() }
        val act = if (n > 0) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        var done = 0
        if (b != null) repeat(kotlin.math.abs(n).coerceIn(1, 30)) { if (b.performAction(act)) { done++; Thread.sleep(250) } }
        Thread.sleep(300)
        if (done == 0 || dump() == before) {
            // the scroll action did nothing (web pages, some TV lists): swipe like a finger
            val dm = resources.displayMetrics; val w = dm.widthPixels.toFloat(); val h = dm.heightPixels.toFloat()
            repeat(kotlin.math.abs(n).coerceIn(1, 10)) {
                if (n > 0) gesture(w / 2, h * 0.8f, w / 2, h * 0.25f, 350) else gesture(w / 2, h * 0.25f, w / 2, h * 0.8f, 350)
                Thread.sleep(600)
            }
            return "swiped ${kotlin.math.abs(n)}"
        }
        return "scrolled $done"
    }

    fun dump(): String {
        val roots = appRoots(); val root = roots.firstOrNull() ?: return "no window"
        val sb = StringBuilder("App: ${root.packageName}\n"); var n = 0
        fun walk(x0: AccessibilityNodeInfo?) {
            if (n > 90 || sb.length > 4500) return
            val x = fresh(x0) ?: return
            if (!x.isVisibleToUser) return
            val own = (x.text ?: x.contentDescription ?: (if (android.os.Build.VERSION.SDK_INT >= 26) x.hintText else null))?.toString()?.replace('\n', ' ')?.trim()?.take(80)
            // a clickable card with texts inside: one line, so the model can click it by any of its words
            val t = (if (card(x)) allText(x).take(110).ifEmpty { own } else own).let { if (it.isNullOrEmpty()) iconName(x) else it }
            if (!t.isNullOrEmpty() || x.isEditable) {
                val tag = buildString {
                    if (x.isEditable) append("[field]") else if (x.isClickable || x.isCheckable) append("[button]") else if (x.isFocusable) append("[item]")
                    if (x.isFocused) append("[focused]"); if (x.isChecked) append("[on]"); if (x.isSelected) append("[selected]")
                }
                sb.append(tag).append(' ').append(t ?: "(empty)").append('\n'); n++
                if (card(x) && !t.isNullOrEmpty()) return
            }
            for (i in 0 until x.childCount) walk(x.getChild(i))
        }
        for ((wi, r) in roots.withIndex()) { if (wi > 0) sb.append("-- under it:\n") else if (roots.size > 1) sb.append("-- popup on top (choose here first):\n"); walk(r) }
        return sb.toString()
    }

    /** Clicks what matches [q]: all its words in the item's text (a card counts with all texts inside); exact title first, text fields last. */
    /** A small item at the left edge of the screen: part of a TV app's side menu. */
    private fun sideMenu(n: AccessibilityNodeInfo): Boolean {
        val r = android.graphics.Rect(); n.getBoundsInScreen(r); val w = resources.displayMetrics.widthPixels
        return !r.isEmpty && r.right < w / 4 && r.left < w / 12
    }
    private fun menuFocus(): AccessibilityNodeInfo? =
        appRoots().firstNotNullOfOrNull { try { it.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) } catch (e: Exception) { null } }?.takeIf { sideMenu(it) }
    private fun menuByKeys(c: AccessibilityNodeInfo, name: String) {
        Thread.sleep(1200)
        for (attempt in 0..1) {
            if (menuFocus() == null) return
            android.util.Log.i("GlassAI", "still in the side menu, using keys ($attempt): $name")
            if (attempt == 1) {   // a folded menu ignores OK: leave it and come back, then it is open
                Shell.key(this, KeyEvent.KEYCODE_DPAD_RIGHT); Thread.sleep(500)
                Shell.key(this, KeyEvent.KEYCODE_DPAD_LEFT); Thread.sleep(700)
            }
            val want = android.graphics.Rect(); c.refresh(); c.getBoundsInScreen(want)
            var there = false
            for (i in 0 until 10) {
                val f = menuFocus() ?: return
                val r = android.graphics.Rect(); f.getBoundsInScreen(r)
                if (kotlin.math.abs(r.centerY() - want.centerY()) <= maxOf(8, want.height() / 2)) { there = true; break }
                Shell.key(this, if (r.centerY() < want.centerY()) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP); Thread.sleep(200)
            }
            if (!there) continue
            Shell.key(this, KeyEvent.KEYCODE_DPAD_CENTER); Thread.sleep(1500)
        }
    }
    /**
     * A side menu without adb (HDrezka on TV boxes): focus unfolds it, then a click opens the item. A tap would only drop the focus.
     * Nothing changes at all = the app's menu is stuck (it remembers "open" from its last window): restart the app, then once more.
     * null: the menu did not react, the caller goes on with the usual ways.
     */
    private fun menuNoAdb(c: AccessibilityNodeInfo, before: String, retry: String?): String? {
        fun plain(d: String) = d.replace("[focused]", "").replace("[selected]", "")
        /** Waits until the screen differs from [was] and stands still. */
        fun changed(was: String, ms: Long): Boolean {
            val end = System.currentTimeMillis() + ms; var last = ""
            while (System.currentTimeMillis() < end) { Thread.sleep(250); val d = plain(dump()); if (d != was && d == last) return true; last = d }
            return false
        }
        val name = allText(c).ifEmpty { iconName(c) ?: "" }.take(80); val was = plain(before)
        c.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        if (changed(was, 1500)) {
            // unfolded: the item itself now
            val open = plain(dump()); c.refresh(); c.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            return if (changed(open, 3000)) "clicked: $name" else null
        }
        c.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (changed(was, 1500)) {
            if (menuFocus() == null) return "clicked: $name"
            val open = plain(dump()); c.refresh(); c.performAction(AccessibilityNodeInfo.ACTION_CLICK); changed(open, 3000)
            return "clicked: $name"
        }
        val pkg = c.packageName?.toString() ?: return null
        if (retry == null || pkg == packageName || (lastRestart[pkg] ?: 0L) > System.currentTimeMillis() - 60_000) return null
        lastRestart[pkg] = System.currentTimeMillis()
        android.util.Log.i("GlassAI", "menu of $pkg does not react, restarting the app")
        if (!restartApp(pkg)) return null
        return click(retry, again = true)
    }
    private val lastRestart = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val clock = Regex("(^|\\s)\\d{1,2}:\\d\\d(:\\d\\d)?(\\s|$)")
    /** The player's controls are on screen: times of the film among the texts. */
    fun playerBar() = dump().lines().drop(1).count { !it.startsWith("[") && clock.containsMatchIn(it) } >= 1
    /** A film player: almost nothing on screen, or its controls. */
    fun inPlayer() = dump().lines().count { it.isNotBlank() } <= 4 || playerBar()
    /** Back until the film's player is closed (the first Back may only hide its controls). */
    fun leavePlayer() {
        val pkg = rootInActiveWindow?.packageName ?: return
        for (i in 0 until 3) {
            if (!inPlayer() || rootInActiveWindow?.packageName != pkg) return
            performGlobalAction(GLOBAL_ACTION_BACK); Thread.sleep(1300)
        }
    }
    /** Closes an app without adb (Home, then out of memory) and opens it again; waits for its screen. */
    fun restartApp(pkg: String): Boolean {
        val i = packageManager.getLeanbackLaunchIntentForPackage(pkg) ?: packageManager.getLaunchIntentForPackage(pkg) ?: return false
        // an open film player would stay behind as a separate window and come back instead of the next film
        if (rootInActiveWindow?.packageName == pkg && !Shell.available(this)) leavePlayer()
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        // Android kills only what has really left the screen: wait for that, and ask more than once
        val gone = System.currentTimeMillis() + 6000
        while (System.currentTimeMillis() < gone) { Thread.sleep(200); if (OwnKeys.front && rootInActiveWindow?.packageName == packageName) break }
        if (Shell.run(this, "am force-stop $pkg") == null) {
            val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
            repeat(3) { Thread.sleep(900); am.killBackgroundProcesses(pkg) }
        }
        Thread.sleep(500)
        startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val end = System.currentTimeMillis() + 15_000; var last = ""; var same = 0
        while (System.currentTimeMillis() < end) {
            Thread.sleep(400); val d = dump()
            if (d.startsWith("App: $pkg") && d.lines().size > 6 && d == last) { if (++same >= 2) return true } else same = 0
            last = d
        }
        return last.startsWith("App: $pkg")
    }
    fun click(q: String, again: Boolean = false): String {
        val retry = if (again) null else q
        val roots = appRoots(); if (roots.isEmpty()) return "no window"; var layer = 0
        fun norm(s: String) = s.lowercase().replace('ё', 'е').replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        val want = norm(q); if (want.isEmpty()) return "empty text"
        val words = want.split(' ')
        var best: AccessibilityNodeInfo? = null; var bestScore = Int.MAX_VALUE
        fun walk(x0: AccessibilityNodeInfo?) {
            val x = fresh(x0) ?: return
            if (!x.isVisibleToUser) return
            val own = norm((x.text ?: x.contentDescription)?.toString() ?: "")
            val full = if (card(x)) norm(allText(x)) else own.ifEmpty { iconName(x)?.let { norm(it) } ?: "" }
            val hit = words.all { it in full }
            if (hit && full.isNotEmpty()) {
                var score = full.length
                if (own == want || full.startsWith(want)) score -= 1000
                if (x.isEditable) score += 5000
                if (!clickable(x)) score += 200
                score += layer * 3000   // the popup on top wins over the same text in the app under it
                if (score < bestScore) { best = x; bestScore = score }
            }
            for (i in 0 until x.childCount) walk(x.getChild(i))
        }
        for ((li, r) in roots.withIndex()) { layer = li; walk(r) }
        val b = best ?: return "not found on screen: $q"
        val name = allText(b).take(80).ifEmpty { q }
        var c: AccessibilityNodeInfo? = b
        while (c != null && !c.isClickable) c = c.parent
        val before = if (Shell.available(this)) null else dump()
        if (before != null && c != null && sideMenu(c)) menuNoAdb(c, before, retry)?.let { return it }
        if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_FOCUS).let { c.performAction(AccessibilityNodeInfo.ACTION_CLICK) }) {
            // without adb: TV menus often ignore an accessibility click (only focus moves). Nothing changed -> a real tap on it.
            if (before != null) {
                Thread.sleep(700)
                val now = dump().replace("[focused]", ""); if (now == before.replace("[focused]", "")) {
                    val rr = android.graphics.Rect(); c.getBoundsInScreen(rr)
                    if (!rr.isEmpty) { gesture(rr.exactCenterX(), rr.exactCenterY(), null, null, 60); Thread.sleep(600); return "tapped: $name" }
                }
            }
            // with adb: an item of a side menu often only takes the focus or unfolds the menu (HDrezka). A menu item that worked
            // gives the focus away to the page it opened; focus still in the menu = walk to the item and press OK like the remote
            if (before == null && sideMenu(c)) menuByKeys(c, name)
            return "clicked: $name"
        }
        // TV apps often react only to the remote: move focus onto the item and press OK
        var f: AccessibilityNodeInfo? = b
        while (f != null && !f.isFocusable) f = f.parent
        if (f != null && (f.isFocused || f.performAction(AccessibilityNodeInfo.ACTION_FOCUS))) {
            Thread.sleep(250)
            if (Shell.key(this, KeyEvent.KEYCODE_DPAD_CENTER)) return "clicked: $name"
        }
        // last resort: a tap on its centre
        val r = android.graphics.Rect(); b.getBoundsInScreen(r)
        if (!r.isEmpty && Shell.run(this, "input tap ${r.centerX()} ${r.centerY()}") != null) return "tapped: $name"
        // no adb (TV boxes): a tap gesture from the accessibility service
        if (!r.isEmpty) { (c ?: b).let { n -> val rr = android.graphics.Rect(); n.getBoundsInScreen(rr); if (!rr.isEmpty) r.set(rr) }; gesture(r.exactCenterX(), r.exactCenterY(), null, null, 60); return "tapped: $name" }
        return "found but could not click: $q. Try moving focus with key up/down/left/right and key ok."
    }

    fun type(t: String, submit: Boolean): String {
        var f = try { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) } catch (e: Exception) { null }
        if (f == null || !f.isEditable) {
            fun first(x: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
                if (x == null) return null; if (x.isEditable && x.isVisibleToUser) return x
                for (i in 0 until x.childCount) first(x.getChild(i))?.let { return it }; return null
            }
            f = first(rootInActiveWindow)
            f?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        val node = f ?: return "no text field on screen"
        return if (setText(node, t, submit)) "typed" else "could not type"
    }

    // ---------- small status bubble over any app ----------
    private var bubbleView: TextView? = null
    private val hideRun = Runnable { hideBubble() }
    fun bubble(text: String, ms: Long) {
        ui.post {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val s = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) / 1920f
            var v = bubbleView
            if (v == null) {
                v = TextView(this).apply {
                    setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_PX, 28 * s); typeface = Fonts.bold
                    background = GlassUi.solid(s, 30f, 0x55E59BFF)
                    val p = (30 * s).roundToInt(); setPadding(p, (p * .6f).roundToInt(), p, (p * .6f).roundToInt())
                    maxWidth = (1300 * s).roundToInt(); setLineSpacing(0f, 1.2f)
                }
                val lp = WindowManager.LayoutParams(-2, -2, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = (60 * s).roundToInt() }
                try { wm.addView(v, lp); bubbleView = v } catch (e: Exception) { return@post }
                v.alpha = 0f; v.animate().alpha(1f).setDuration(200).start()
            }
            v.text = text
            ui.removeCallbacks(hideRun)
            if (ms > 0) ui.postDelayed(hideRun, ms)
        }
    }
    fun hideBubble() {
        val v = bubbleView ?: return
        bubbleView = null
        v.animate().alpha(0f).setDuration(200).withEndAction { try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(v) } catch (e: Exception) { } }.start()
    }
}

/** System speech recognizer backed by Gemini: the mic buttons inside other apps (SmartTube, keyboards) use it. */
class GlassRecognizer : RecognitionService() {
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var gen = 0
    private var rec: VoiceRec? = null

    override fun onStartListening(intent: Intent?, cb: Callback) {
        val my = ++gen
        AiSession.init(this); AiSession.stopVoice()
        val p = AiSession.prefs(); val k = p.getString("gemini_key", "")?.trim().orEmpty()
        if (k.isEmpty()) { safe { cb.error(SpeechRecognizer.ERROR_CLIENT) }; return }
        safe { cb.readyForSpeech(Bundle()) }
        GlassAccess.inst?.bubble(AiSession.L("🎤 Говорите…", "🎤 Говоріть…"), 0)
        var began = false
        rec?.stop()
        rec = VoiceRec({ l -> ui.post { if (my == gen) { if (!began && l > 0.15f) { began = true; safe { cb.beginningOfSpeech() } }; safe { cb.rmsChanged(l * 10f) } } } }, { wav ->
            ui.post {
                if (my != gen) return@post
                if (wav == null) { GlassAccess.inst?.hideBubble(); safe { cb.error(SpeechRecognizer.ERROR_SPEECH_TIMEOUT) }; return@post }
                safe { cb.endOfSpeech() }
                GlassAccess.inst?.bubble(AiSession.L("Распознаю…", "Розпізнаю…"), 0)
                thread {
                    val t = try { Gemini.transcribe(p, k, wav) } catch (e: Exception) { "" }
                    ui.post {
                        if (my != gen) return@post
                        if (t.isBlank()) { GlassAccess.inst?.hideBubble(); safe { cb.error(SpeechRecognizer.ERROR_NO_MATCH) }; return@post }
                        GlassAccess.inst?.bubble(t, 1500)
                        safe { cb.results(Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(t)); putFloatArray(SpeechRecognizer.CONFIDENCE_SCORES, floatArrayOf(1f)) }) }
                    }
                }
            }
        }).also { it.start() }
    }
    override fun onStopListening(cb: Callback) { rec?.stop() }
    override fun onCancel(cb: Callback) { gen++; rec?.stop(); GlassAccess.inst?.hideBubble() }
    private inline fun safe(f: () -> Unit) { try { f() } catch (e: Exception) { } }
}

/** RecognizerIntent.ACTION_RECOGNIZE_SPEECH for apps that ask for voice input by intent. */
class VoiceInputActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var label: TextView
    private lateinit var level: View
    private var done = false
    private val rec = VoiceRec({ l -> ui.post { if (::level.isInitialized) level.scaleX = 0.05f + l * 0.95f } }, { wav -> ui.post { recorded(wav) } })

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        AiSession.init(this); AiSession.stopVoice()
        val s = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) / 1920f
        fun d(v: Number) = (v.toFloat() * s).roundToInt()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            background = GlassUi.solid(s, 34f, 0x55E59BFF)
            setPadding(d(50), d(36), d(50), d(36))
        }
        label = TextView(this).apply { setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_PX, 34 * s); typeface = Fonts.bold; text = AiSession.L("🎤 Говорите…", "🎤 Говоріть…") }
        card.addView(label)
        level = View(this)
        level.background = GradientDrawable().apply { setColor(0xFFE59BFF.toInt()); cornerRadius = 4 * s }
        level.pivotX = 0f; level.scaleX = 0.05f
        card.addView(level, LinearLayout.LayoutParams(d(420), d(6)).apply { topMargin = d(20) })
        val root = FrameLayout(this)
        root.addView(card, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = d(110) })
        setContentView(root)
        if (AiSession.prefs().getString("gemini_key", "").isNullOrBlank()) { setResult(RESULT_CANCELED); finish(); return }
        rec.start()
    }

    private fun recorded(wav: ByteArray?) {
        if (done) return
        if (wav == null) { setResult(RESULT_CANCELED); finish(); return }
        label.text = AiSession.L("Распознаю…", "Розпізнаю…")
        val p = AiSession.prefs(); val k = p.getString("gemini_key", "")?.trim().orEmpty()
        thread {
            val t = try { Gemini.transcribe(p, k, wav) } catch (e: Exception) { "" }
            ui.post {
                if (done) return@post
                done = true
                if (t.isBlank()) setResult(RESULT_CANCELED)
                else setResult(RESULT_OK, Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf(t)).putExtra(RecognizerIntent.EXTRA_CONFIDENCE_SCORES, floatArrayOf(1f)))
                finish()
            }
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_BACK) { if (e.action == KeyEvent.ACTION_UP) { done = true; rec.stop(); setResult(RESULT_CANCELED); finish() }; return true }
        if (e.keyCode == KeyEvent.KEYCODE_VOICE_ASSIST || e.keyCode == KeyEvent.KEYCODE_DPAD_CENTER) { if (e.action == KeyEvent.ACTION_UP) rec.stop(); return true }
        return super.dispatchKeyEvent(e)
    }
    override fun onStop() { super.onStop(); if (!done) { done = true; rec.stop(); setResult(RESULT_CANCELED); finish() } }
    override fun finish() { super.finish(); overridePendingTransition(0, 0) }
}

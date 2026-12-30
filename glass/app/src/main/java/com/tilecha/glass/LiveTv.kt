package com.tilecha.glass

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.*
import android.widget.*
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/** One channel from an M3U playlist, with the HTTP headers some streams require. */
data class Channel(val name: String, val group: String, val url: String, val referer: String?, val ua: String?, val genres: List<String> = emptyList(),
                   /** Seconds of video the server keeps in the playlist (0 = unknown): how far behind the live edge we may start. */
                   val win: Int = 0,
                   /** Other working streams of the same channel: the player goes to them when this one breaks. */
                   val alts: List<Channel> = emptyList()) {
    fun json(): JSONObject = JSONObject().put("n", name).put("g", group).put("u", url).put("r", referer ?: "").put("a", ua ?: "").put("c", genres.joinToString(";")).put("w", win)
        .also { j -> if (alts.isNotEmpty()) j.put("alt", JSONArray().also { a -> alts.forEach { a.put(it.json()) } }) }
    companion object {
        fun of(j: JSONObject): Channel = Channel(j.getString("n"), j.getString("g"), j.getString("u"), j.optString("r").ifEmpty { null }, j.optString("a").ifEmpty { null },
            j.optString("c").split(';').filter { it.isNotBlank() }, j.optInt("w"),
            j.optJSONArray("alt")?.let { a -> List(a.length()) { of(a.getJSONObject(it)) } } ?: emptyList())
    }
}

/**
 * Free public channel lists (iptv-org) + a health check: a channel is kept only if its playlist and
 * the first media segment actually download from this TV. The working list is cached for 12 h.
 */
object Channels {
    private const val DEFAULT_UA = "Mozilla/5.0 (Linux; Android 11) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36"
    @Volatile var list: List<Channel> = emptyList()
    /** What Up/Down switches through in the player: the group or genre the channel was picked from. */
    @Volatile var playing: List<Channel> = emptyList()
    /** A channel is on screen: the background re-check of the list waits, it would take the Wi-Fi from the video. */
    @Volatile var watching = false
        set(v) { if (v) watched++; field = v }
    @Volatile private var watched = 0

    fun cached(ctx: Context, anyAge: Boolean = false): List<Channel>? {
        val p = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE)
        if (!anyAge && System.currentTimeMillis() - p.getLong("ch_t", 0) > 12 * 3600_000L) return null
        if (p.getInt("ch_v", 0) < 4 && !anyAge) return null   // old cache without genres / spare streams
        val r = try { val a = JSONArray(p.getString("ch", "[]")); List(a.length()) { Channel.of(a.getJSONObject(it)) } } catch (e: Exception) { null }
        // channels added to the default favourites later: add them once to an existing list
        if (r != null && p.getInt("fav_seed", 0) < 2) { list = r; reseed(ctx); p.edit().putInt("fav_seed", 2).apply() }
        return r
    }

    /** Lowercase Latin letters and digits only, Cyrillic transliterated: "Дом кино" == "Dom kino". */
    fun norm(s: String): String {
        val map = mapOf('а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'ґ' to "g", 'д' to "d", 'е' to "e", 'ё' to "e", 'є' to "ye", 'ж' to "zh", 'з' to "z", 'и' to "i", 'і' to "i", 'ї' to "yi", 'й' to "y",
            'к' to "k", 'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch",
            'ш' to "sh", 'щ' to "shch", 'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya")
        val sb = StringBuilder()
        for (ch in s.lowercase()) { val m = map[ch]; if (m != null) sb.append(m) else if (ch.isLetterOrDigit() && ch.code < 128) sb.append(ch) }
        return sb.toString()
    }

    /** The same channel under different spellings and qualities: "Russia-1 (1080p)" == "Россия 1", "NTV +2" != "NTV". */
    fun key(name: String): String = norm(name.replace(Regex("(?i)\\b(u?hd|fhd|sd|viju)\\b|\\([^)]*\\)"), " ").replace("+", " plus "))
        .replace(Regex("^russia(?=[1k])"), "rossiya").replace(Regex("^rossiyak"), "kultura")

    private val GENRES = mapOf(
        "movies" to ("Кино" to "Кіно"), "series" to ("Сериалы" to "Серіали"), "news" to ("Новости" to "Новини"), "kids" to ("Детские" to "Дитячі"),
        "animation" to ("Мультфильмы" to "Мультфільми"), "music" to ("Музыка" to "Музика"), "sports" to ("Спорт" to "Спорт"), "documentary" to ("Документальные" to "Документальні"),
        "entertainment" to ("Развлекательные" to "Розважальні"), "comedy" to ("Юмор" to "Гумор"), "general" to ("Общие" to "Загальні"), "culture" to ("Культура" to "Культура"),
        "education" to ("Познавательные" to "Пізнавальні"), "science" to ("Наука" to "Наука"), "lifestyle" to ("Стиль жизни" to "Стиль життя"), "cooking" to ("Кулинария" to "Кулінарія"),
        "travel" to ("Путешествия" to "Подорожі"), "outdoor" to ("Природа и охота" to "Природа й полювання"), "auto" to ("Авто" to "Авто"), "family" to ("Семейные" to "Сімейні"),
        "classic" to ("Классика" to "Класика"), "religious" to ("Религия" to "Релігія"), "business" to ("Бизнес" to "Бізнес"), "legislative" to ("Парламент" to "Парламент"),
        "shop" to ("Магазины" to "Магазини"), "relax" to ("Релакс" to "Релакс"), "weather" to ("Погода" to "Погода"), "undefined" to ("Без жанра" to "Без жанру"))
    fun genreName(g: String, uk: Boolean) = GENRES[g]?.let { if (uk) it.second else it.first } ?: g.replaceFirstChar { it.uppercase() }
    /** Channels he asked for (for his mother): the first-run seed of the favourites, and checked first. */
    private val FAV = listOf("^domashniy$", "^domkino", "^mir(\\d|hd)?$", "^nashenovoekino", "^nashekino", "^(viju)?tv1000", "illyuzion", "^russkoekino",
        "^ntvrussia1?$", "^ntvserie", "^kultura$", "^zvezdahd$", "^smotrimchestnyydetektiv", "^smotrim100(serial|lyubov)")
        .map { Regex(it) }
    private fun seed(c: Channel) = norm(c.name).let { n -> FAV.any { it.containsMatchIn(n) } }

    /** Favourites: transliterated names (survive a playlist refresh), in the order they were added. Edited with the heart (Menu key). */
    private var favSet: LinkedHashSet<String>? = null
    private fun favs(ctx: Context): LinkedHashSet<String> = favSet ?: run {
        val p = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE)
        val s = LinkedHashSet<String>()
        val saved = p.getString("ch_fav", null)
        if (saved != null) JSONArray(saved).let { for (i in 0 until it.length()) s += it.getString(i) }
        else list.filter { seed(it) }.forEach { s += norm(it.name) }
        s.also { if (saved != null || list.isNotEmpty()) { favSet = it; if (saved == null) save(ctx) } }   // seed only once the list is known
    }
    private fun save(ctx: Context) { ctx.getSharedPreferences("glass", Context.MODE_PRIVATE).edit().putString("ch_fav", JSONArray(favs(ctx).toList()).toString()).apply() }
    fun isFav(ctx: Context, c: Channel) = norm(c.name) in favs(ctx)
    fun favList(ctx: Context): List<Channel> { val f = favs(ctx).toList(); return list.filter { norm(it.name) in f }.sortedBy { f.indexOf(norm(it.name)) }.distinctBy { norm(it.name) } }
    /** Returns the new state. */
    fun toggleFav(ctx: Context, c: Channel): Boolean {
        val s = favs(ctx); val n = norm(c.name)
        val on = if (n in s) { s.remove(n); false } else { s.add(n); true }
        favSet = s; save(ctx)
        val p = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE)
        val un = (p.getStringSet("ch_unfav", emptySet()) ?: emptySet()).toMutableSet(); if (on) un.remove(n) else un.add(n)
        p.edit().putStringSet("ch_unfav", un).apply(); return on
    }
    private fun priority(ctx: Context, c: Channel) = seed(c) || norm(c.name) in (favSet ?: emptySet<String>())
    /** After a refresh: wanted channels that came back join the favourites, unless he removed them himself. */
    private fun reseed(ctx: Context) {
        val p = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE)
        val un = p.getStringSet("ch_unfav", emptySet()) ?: emptySet()
        val s = favs(ctx)
        list.filter { seed(it) }.map { norm(it.name) }.filter { it !in un }.forEach { s.add(it) }
        favSet = s; save(ctx)
    }

    /** [sources]: playlist URL to the group name shown in the list. */
    private fun freeTv(uk: Boolean) = if (uk) mapOf("russia" to "Росія", "ukraine" to "Україна", "belarus" to "Білорусь") else mapOf("russia" to "Россия", "ukraine" to "Украина", "belarus" to "Беларусь")
    fun refresh(ctx: Context, sources: List<Pair<String, String>>, progress: (Int, Int) -> Unit): List<Channel> {
        val all = mutableListOf<Channel>()
        val countries = freeTv(ctx.getSharedPreferences("glass", Context.MODE_PRIVATE).getString("lang", "ru") == "uk")
        for ((url, grp) in sources) try {
            val got = parse(fetch(url, null, null, 20000, cap = 3_000_000), grp)
            // Free-TV (one list for the whole world, group-title = country): keep RU / UA / BY, grouped by country
            all += if ("Free-TV" !in url) got else got.mapNotNull { c -> countries[c.genres.firstOrNull()]?.let { g -> c.copy(group = g, genres = listOf("undefined")) } }
        } catch (e: Exception) { }
        val uniq = all.filter { !it.name.contains("Geo-blocked", true) }.distinctBy { it.url }.sortedBy { if (priority(ctx, it)) 0 else 1 }   // the wanted ones are checked first
        class Hit(val i: Int, val c: Channel, val ladder: Boolean, val ms: Long)
        val ok = java.util.Collections.synchronizedList(mutableListOf<Hit>())
        val done = AtomicInteger()
        val pool = Executors.newFixedThreadPool(16)
        // second chance with a longer wait: busy servers and the TV's slow Wi-Fi drop many good streams on the first try
        uniq.forEachIndexed { i, c -> pool.execute {
            var t0 = 0L; var got: Pair<Int, Boolean>?
            do {   // a check cut short because a channel was opened is done again later
                while (watching) Thread.sleep(500)
                val w = watched; t0 = System.currentTimeMillis()
                got = probe(c) ?: if (w == watched) probe(c, 12000) else null
            } while (got == null && w != watched)
            got?.let { ok += Hit(i, c.copy(win = it.first), it.second, System.currentTimeMillis() - t0) }
            progress(done.incrementAndGet(), uniq.size)
        } }
        pool.shutdown()
        var left = 360   // seconds of checking; time spent watching does not count
        while (left > 0 && !pool.awaitTermination(1, java.util.concurrent.TimeUnit.SECONDS)) if (!watching) left--
        // streams of one channel together: those with several qualities first (they survive a slow network), then the quicker ones
        val same = ok.toList().groupBy { key(it.c.name) }.mapValues { (_, l) -> l.sortedWith(compareBy({ !it.ladder }, { it.ms })).map { it.c } }
        val res = ok.toList().sortedBy { it.i }.map { it.c }.distinctBy { it.group + "|" + it.name }.map { c ->
            c.copy(alts = same[key(c.name)].orEmpty().filter { it.url != c.url }.distinctBy { it.url }.take(4)) }
        val old = cached(ctx, anyAge = true).orEmpty()
        if (res.size < old.size / 3) return old   // the internet was down during the check: keep the list we had
        list = res; reseed(ctx)
        val a = JSONArray(); res.forEach { a.put(it.json()) }
        ctx.getSharedPreferences("glass", Context.MODE_PRIVATE).edit().putString("ch", a.toString()).putLong("ch_t", System.currentTimeMillis()).putInt("ch_v", 4).apply()
        return res
    }

    private fun parse(text: String, grp: String): List<Channel> {
        val out = mutableListOf<Channel>()
        var name = ""; var ref: String? = null; var ua: String? = null; var genres = emptyList<String>()
        fun attr(ln: String, a: String) = Regex("$a=\"([^\"]*)\"").find(ln)?.groupValues?.get(1)
        for (raw in text.lineSequence()) {
            val ln = raw.trim()
            when {
                ln.startsWith("#EXTINF") -> {
                    name = ln.substringAfterLast(',').trim(); ref = attr(ln, "http-referrer"); ua = attr(ln, "http-user-agent")
                    genres = (attr(ln, "group-title") ?: "").split(';').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
                }
                ln.startsWith("#EXTVLCOPT:http-referrer=") -> ref = ln.substringAfter('=')
                ln.startsWith("#EXTVLCOPT:http-user-agent=") -> ua = ln.substringAfter('=')
                ln.startsWith("http") && name.isNotEmpty() -> {
                    val clean = name.replace(Regex("\\s*\\[.*?]"), "").replace(Regex("\\s*\\(\\d+p\\)"), "").trim()
                    out += Channel(clean, grp, ln, ref, ua, genres.ifEmpty { listOf("undefined") }); name = ""
                }
            }
        }
        return out
    }

    private val finalUrl = ThreadLocal<String>()
    /** GET with redirects followed by hand (HttpURLConnection will not go http -> https); the final URL is in [finalUrl]. */
    private fun fetch(u0: String, ref: String?, ua: String?, timeout: Int, range: Boolean = false, cap: Int = 300_000): String {
        var u = u0
        val w = watched
        repeat(4) {
            if (w != watched) throw RuntimeException("stopped: a channel was opened")
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = timeout; c.readTimeout = timeout; c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", ua ?: DEFAULT_UA)
            if (ref != null) c.setRequestProperty("Referer", ref)
            if (range) c.setRequestProperty("Range", "bytes=0-4095")
            val code = c.responseCode
            if (code in 300..399) { u = URL(URL(u), c.getHeaderField("Location") ?: throw RuntimeException("$code")).toString(); c.disconnect(); return@repeat }
            if (code !in 200..299) throw RuntimeException("$code")
            finalUrl.set(u)
            val s = c.inputStream
            return if (range) { val b = ByteArray(4096); val n = s.read(b); s.close(); if (n <= 0) throw RuntimeException("empty"); "ok" }
                   else s.bufferedReader().use { r -> val sb = StringBuilder(); val buf = CharArray(8192); while (sb.length < cap && w == watched) { val n = r.read(buf); if (n < 0) break; sb.append(buf, 0, n) }; sb.toString() }   // a raw stream never ends: cap it
        }
        throw RuntimeException("redirects")
    }

    /** Playlist -> (variant playlist) -> first segment must all respond. Returns (seconds in the playlist, has several qualities) or null. */
    fun probe(c: Channel, t: Int = 6000): Pair<Int, Boolean>? = try {
        var url = c.url
        var pl = fetch(url, c.referer, c.ua, t); url = finalUrl.get() ?: url
        if (!pl.contains("#EXTM3U")) throw RuntimeException("not a playlist: " + pl.take(40).replace("\n", " "))
        val ladder = Regex("#EXT-X-STREAM-INF").findAll(pl).count() > 1
        if (pl.contains("#EXT-X-STREAM-INF")) {
            val v = pl.lines().first { it.isNotBlank() && !it.startsWith("#") }.trim()
            url = URL(URL(url), v).toString(); pl = fetch(url, c.referer, c.ua, t); url = finalUrl.get() ?: url
        }
        val seg = pl.lines().firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim()
        if (seg == null) null else {
            fetch(URL(URL(url), seg).toString(), c.referer, c.ua, t, range = true)
            Regex("#EXTINF:([\\d.]+)").findAll(pl).sumOf { it.groupValues[1].toDoubleOrNull() ?: 0.0 }.toInt() to ladder
        }
    } catch (e: Exception) { if (t > 6000) android.util.Log.i("GlassTV", "dead: ${c.name} (${c.group}): ${e.javaClass.simpleName} ${e.message}"); null }

    fun ua(c: Channel) = c.ua ?: DEFAULT_UA
}

/**
 * Full-screen live TV. The channel never changes by itself: when a stream breaks or hangs, the player reconnects,
 * then tries lower quality and the spare streams of the same channel, and keeps trying until the viewer switches.
 * Up/Down = previous/next channel, OK = channel list, Back = exit. */
class LiveTvActivity : Activity() {
    private var player: ExoPlayer? = null
    private lateinit var banner: TextView
    private lateinit var listBox: FrameLayout
    private lateinit var listView: ListView
    private var idx = 0
    private val ui = Handler(Looper.getMainLooper())
    private var S = 1f
    private fun d(v: Number) = (v.toFloat() * S).roundToInt()
    private val chans get() = Channels.playing.ifEmpty { Channels.list }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        S = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) / 1920f
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val surface = SurfaceView(this)
        root.addView(surface, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
        banner = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 34 * S); setTextColor(Color.WHITE); typeface = Fonts.bold
            background = GlassUi.solid(S, 26f)
            setPadding(d(34), d(20), d(34), d(20))
        }
        root.addView(banner, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { setMargins(d(80), d(60), 0, 0) })
        listBox = FrameLayout(this).apply {
            background = GlassUi.solid(S, 34f)
            visibility = View.GONE; setPadding(d(16), d(16), d(16), d(16))
        }
        // focused row: the light pill of the home screen bars, with dark text (see openList)
        listView = ListView(this).apply { divider = null; dividerHeight = d(6); isVerticalScrollBarEnabled = false; selector = GradientDrawable().apply { setColor(0xEEF4F1EA.toInt()); cornerRadius = 30 * S }
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) { (adapter as? ArrayAdapter<*>)?.notifyDataSetChanged() }
                override fun onNothingSelected(p: android.widget.AdapterView<*>?) {} } }
        listBox.addView(listView, FrameLayout.LayoutParams(-1, -1))
        root.addView(listBox, FrameLayout.LayoutParams(d(620), -1, Gravity.START).apply { setMargins(d(60), d(60), 0, d(60)) })
        setContentView(root)

        val weak = (getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager).let { am -> android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem < 1_500_000_000L }
        val p = ExoPlayer.Builder(this, DefaultRenderersFactory(this).setEnableDecoderFallback(true))
            // a deep buffer: up to a minute ahead, so a short network drop is not seen at all
            .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(45_000, 60_000, 4_000, 6_000)
                .setTargetBufferBytes((if (weak) 28 else 40) * 1024 * 1024).setPrioritizeTimeOverSizeThresholds(false).build())
            .build()
        p.setVideoSurfaceView(surface)
        if (weak) p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setMaxVideoSize(1280, 720).build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                log("error ${e.errorCodeName}: ${e.cause?.message}")
                // our place fell out of the server's playlist: go on from the live edge, the stream itself is fine
                if (e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - behindAt < 60_000) { near = true; recover(sources.size > 1) }   // twice in a minute: the server is slow
                    else { readyAt = 0; startedAt = now; waitFrom = now; movedAt = now; p.seekToDefaultPosition(); p.prepare() }
                    behindAt = now; return
                }
                recover(nextSource = e.errorCode in 4000..4999)   // the decoder cannot play it: no use in repeating
            }
            override fun onTimelineChanged(t: androidx.media3.common.Timeline, reason: Int) {
                if (placed || t.isEmpty) return
                val w = t.getWindow(p.currentMediaItemIndex, androidx.media3.common.Timeline.Window())
                if (w.isPlaceholder || !w.isLive || w.durationMs == C.TIME_UNSET) return
                placed = true
                // start as far from the live edge as the server's playlist allows (up to 45 s): all of that is the reserve
                val from = maxOf(w.durationMs * 3 / 10, w.durationMs - 45_000)
                log("window ${w.durationMs / 1000}s, default start ${w.defaultPositionMs / 1000}s, taking ${from / 1000}s")
                if (from < w.defaultPositionMs - 1000) p.seekTo(from)
            }
            override fun onPlaybackStateChanged(s: Int) {
                val now = SystemClock.elapsedRealtime()
                when (s) {
                    Player.STATE_READY -> { if (readyAt == 0L) { readyAt = now; log("playing after ${now - startedAt} ms: ${stats()}") }; ui.removeCallbacks(fade); ui.postDelayed(fade, 2500) }
                    Player.STATE_BUFFERING -> { waitFrom = now; if (readyAt > 0 && now - readyAt > 3000) onStall(now) }
                    Player.STATE_ENDED -> { log("ended"); recover(false) }
                }
            }
        })
        player = p
        try {
            @Suppress("DEPRECATION")
            wifi = (applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager).createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "glass:tv").apply { setReferenceCounted(false); acquire() }
        } catch (e: Exception) { }
        idx = intent.getIntExtra("idx", 0).coerceIn(0, maxOf(0, chans.size - 1))
        if (chans.isEmpty()) { finish(); return }
        Channels.watching = true
        try { (getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).registerDefaultNetworkCallback(netWatch) } catch (e: Exception) { }
        play(idx); ui.postDelayed(watchdog, 1000)
    }

    // ---- staying on the channel ----
    private var wifi: android.net.wifi.WifiManager.WifiLock? = null
    private var sources: List<Channel> = emptyList()   // the streams of the current channel, best first
    private var si = 0
    private var fails = 0                 // failures since the last 30 s of smooth playback
    private var failFrom = 0L
    private var startedAt = 0L; private var readyAt = 0L; private var waitFrom = 0L
    private var lastPos = -1L; private var lastBuf = -1L; private var movedAt = 0L
    private var lastFrames = -1; private var framesAt = 0L; private var frozen = 0
    private val stalls = ArrayDeque<Long>()
    private val fade = Runnable { banner.animate().alpha(0f).setDuration(400).start() }
    private val restart = Runnable { start() }
    /** Also kept in files/tv_log.txt (last ~300 lines): what happened to the channels while nobody was looking at logcat. */
    private fun log(s: String) {
        val line = "${sources.getOrNull(si)?.name} [${si + 1}/${sources.size}] $s"
        android.util.Log.i("GlassTV", line)
        val t = java.text.SimpleDateFormat("dd.MM HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date())
        val f = java.io.File(filesDir, "tv_log.txt")
        if (!journal.isShutdown) journal.execute { try { if (f.length() > 40_000) f.writeText(f.readLines().takeLast(200).joinToString("\n", postfix = "\n")); f.appendText("$t $line\n") } catch (e: Exception) { } }
    }
    private val journal = Executors.newSingleThreadExecutor()
    private var behindAt = 0L; private var near = false   // near: start closer to the live edge

    private fun stats(): String { val p = player ?: return ""; val v = p.videoFormat
        return "${v?.height ?: 0}p ${(v?.bitrate ?: 0) / 1000}k, net ${androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.getSingletonInstance(this).bitrateEstimate / 1000}k, ahead ${p.totalBufferedDuration / 1000}s, behind live ${p.currentLiveOffset.let { if (it == C.TIME_UNSET) -1 else it / 1000 }}s, ${wifiState()}" }
    @Suppress("DEPRECATION")
    private fun wifiState(): String = try { (applicationContext.getSystemService(WIFI_SERVICE) as android.net.wifi.WifiManager).connectionInfo.let { "wifi ${it.rssi} dBm ${it.linkSpeed} Mbps ${it.frequency} MHz" } } catch (e: Exception) { "" }
    /** The network itself coming and going: written down, and playback goes on the moment it is back. */
    private val netWatch = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onLost(n: android.net.Network) { ui.post { netUp = false; log("NETWORK LOST, ${wifiState()}") } }
        override fun onAvailable(n: android.net.Network) { ui.post {
            netUp = true; log("network is up, ${wifiState()}")
            if (player != null && (fails > 0 || player?.playbackState == Player.STATE_IDLE) && readyAt == 0L) { ui.removeCallbacks(restart); start() }
        } }
    }
    private var ticks = 0
    private var netUp = true
    @Volatile private var bytesAt = 0L   // when the last piece of anything arrived
    private val bytes = object : androidx.media3.datasource.TransferListener {
        override fun onTransferInitializing(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec, net: Boolean) {}
        override fun onTransferStart(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec, net: Boolean) {}
        override fun onBytesTransferred(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec, net: Boolean, n: Int) { if (n > 1000) bytesAt = SystemClock.elapsedRealtime() }
        override fun onTransferEnd(s: androidx.media3.datasource.DataSource, d: androidx.media3.datasource.DataSpec, net: Boolean) {}
    }
    private var placed = false   // the start position inside the playlist is chosen

    private fun noNet() = tr("Пропал Wi-Fi, жду сеть. Канал продолжится сам", "Зник Wi-Fi, чекаю на мережу. Канал продовжиться сам", "Wi-Fi is gone, waiting. The channel will go on by itself")

    /** Several times in a minute the video ran dry: take a lower quality of this stream, or another stream. */
    private fun onStall(now: Long) {
        if (!netUp) { log("stall: no network"); show(noNet()); return }   // not the stream's fault: keep the quality
        stalls.addLast(now); while (stalls.isNotEmpty() && now - stalls.first() > 90_000) stalls.removeFirst()
        log("stall ${stalls.size}: ${stats()}")
        if (stalls.size < 2) return
        stalls.clear()
        val p = player ?: return
        val video = p.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
        val cur = p.videoFormat?.bitrate ?: -1
        val lower = video != null && cur > 0 && (0 until video.length).any { video.getTrackFormat(it).bitrate in 1 until cur }
        if (lower) { log("quality below $cur"); p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setMaxVideoBitrate(cur - 1).build() }
        else if (sources.size > 1) recover(nextSource = true)
    }

    /** Reconnects to the same channel: first the same stream, then the next one, over and over, with growing pauses. */
    private fun recover(nextSource: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!netUp) {   // nothing to look for: the same stream goes on when the network is back (netWatch), the timer is only a spare
            show(noNet()); ui.removeCallbacks(restart); ui.postDelayed(restart, 15_000); readyAt = 0; startedAt = now + 15_000; if (fails == 0) { fails = 1; failFrom = now }; return
        }
        if (fails++ == 0) failFrom = now
        if (sources.size > 1 && (nextSource || fails % 2 == 0)) si = (si + 1) % sources.size
        val pause = if (fails <= sources.size * 2) 300L else minOf(15_000L, 2000L * (fails - sources.size * 2))
        log("reconnect #$fails in $pause ms")
        if (fails > 1) {
            val name = chans.getOrNull(idx)?.name ?: ""
            show(when {
                now - failFrom > 40_000 -> "$name: " + tr("канал сейчас не отвечает, пробую дальше. ▲▼ другой канал", "канал зараз не відповідає, пробую далі. ▲▼ інший канал", "not responding now, still trying. ▲▼ another channel")
                else -> "$name: " + tr("восстанавливаю…", "відновлюю…", "reconnecting…")
            })
        }
        ui.removeCallbacks(restart); ui.postDelayed(restart, pause)
        startedAt = now + pause; waitFrom = startedAt; movedAt = startedAt; framesAt = startedAt; readyAt = 0
    }

    /** Once a second: notices a stream that hangs without reporting an error. */
    private val watchdog: Runnable = object : Runnable {
        override fun run() {
            val p = player ?: return
            ui.postDelayed(this, 1000)
            val now = SystemClock.elapsedRealtime()
            if (now < startedAt || !p.playWhenReady) return
            val pos = p.currentPosition; val buf = p.totalBufferedDuration
            when (p.playbackState) {
                Player.STATE_BUFFERING -> if (netUp) {
                    if (buf > lastBuf + 200 || now - bytesAt < 2000) movedAt = now   // slow, but data is coming
                    if ((now - movedAt > 12_000 && now - waitFrom > 12_000) || now - waitFrom > 40_000) { log("no data"); recover(readyAt == 0L) }
                }
                Player.STATE_READY -> {
                    if (pos != lastPos) movedAt = now
                    // little in reserve: play 5% slower (not noticeable) until 30 s are saved up, then a Wi-Fi drop passes unseen
                    val speed = p.playbackParameters.speed
                    if (speed == 1f && buf < 20_000 && p.isCurrentMediaItemLive) p.setPlaybackSpeed(0.95f) else if (speed < 1f && buf > 30_000) p.setPlaybackSpeed(1f)
                    val frames = p.videoDecoderCounters?.let { it.ensureUpdated(); it.renderedOutputBufferCount } ?: -1
                    if (frames != lastFrames || p.videoFormat == null) framesAt = now
                    lastFrames = frames
                    if (now - movedAt > 8_000) { log("position stuck"); recover(false) }
                    else if (now - framesAt > 12_000 && frozen < 2) { frozen++; log("picture frozen"); recover(false) }   // at most twice: some channels show a still picture
                    else if (fails > 0 && readyAt > 0 && now - readyAt > 30_000) { log("stable again"); fails = 0 }
                }
            }
            lastPos = pos; lastBuf = buf
            if (++ticks % 60 == 0) log("ok: ${stats()}")
        }
    }

    private fun tr(ru: String, uk: String, en: String) = when (getSharedPreferences("glass", MODE_PRIVATE).getString("lang", "ru")) { "uk" -> uk; "en" -> en; else -> ru }
    private fun prefsUk() = getSharedPreferences("glass", MODE_PRIVATE).getString("lang", "ru") == "uk"

    private fun show(t: String) { ui.removeCallbacks(fade); banner.text = t; banner.animate().cancel(); banner.alpha = 1f }

    private fun play(i: Int) {
        val c = chans.getOrNull(i) ?: return
        idx = i
        getSharedPreferences("glass", MODE_PRIVATE).edit().putString("ch_last", c.url).apply()
        show(title(i, c))
        // single-quality streams numbered by quality (playlist_5.m3u8): the lower numbers are the lighter versions
        val lighter = Regex("playlist_(\\d)\\.m3u8$").find(c.url)?.let { m -> (m.groupValues[1].toInt() - 1 downTo 1).map { c.copy(url = c.url.substring(0, m.range.first) + "playlist_$it.m3u8") } }?.take(3).orEmpty()
        sources = (listOf(c) + lighter + c.alts).distinctBy { it.url }
        si = 0; fails = 0; frozen = 0; near = false; behindAt = 0; stalls.clear()
        player?.apply { trackSelectionParameters = trackSelectionParameters.buildUpon().setMaxVideoBitrate(Int.MAX_VALUE).build() }
        ui.removeCallbacks(restart); start()
    }

    private fun start() {
        val c = sources.getOrNull(si) ?: return
        val now = SystemClock.elapsedRealtime()
        startedAt = now; waitFrom = now; movedAt = now; framesAt = now; readyAt = 0; lastPos = -1; lastBuf = -1; lastFrames = -1
        val headers = HashMap<String, String>(); c.referer?.let { headers["Referer"] = it }
        val ds = DefaultHttpDataSource.Factory().setUserAgent(Channels.ua(c)).setDefaultRequestProperties(headers)
            .setConnectTimeoutMs(8000).setReadTimeoutMs(8000).setAllowCrossProtocolRedirects(true).setTransferListener(bytes)
        // the player must not change the speed itself to catch the live edge: that would eat the reserve
        val live = MediaItem.LiveConfiguration.Builder().setMinPlaybackSpeed(1f).setMaxPlaybackSpeed(1f)
        val item = MediaItem.Builder().setUri(Uri.parse(c.url)).setLiveConfiguration(live.build()).build()
        val src = HlsMediaSource.Factory(ds).setAllowChunklessPreparation(true)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(5)).createMediaSource(item)
        placed = near
        player?.apply { setPlaybackSpeed(1f); setMediaSource(src); prepare(); playWhenReady = true }
    }

    private fun title(i: Int, c: Channel) = (if (Channels.isFav(this, c)) "♥ " else "") + "${i + 1}  ${c.name}" +
        if (prefsUk()) "   ·   Меню: ♥ улюблені" else "   ·   Меню: ♥ в любимые"
    /** Menu key: add / remove the channel from the favourites (the ♥ group on top of the channel menu). */
    private fun heart(i: Int, fade: Boolean = true) {
        val c = chans.getOrNull(i) ?: return
        val on = Channels.toggleFav(this, c)
        val uk = prefsUk()
        show((if (on) "♥ " else "") + c.name + ": " + if (on) (if (uk) "додано в улюблені" else "добавлен в любимые") else (if (uk) "прибрано з улюблених" else "убран из любимых"))
        if (fade) ui.postDelayed(this.fade, 2500)
    }

    private fun openList() {
        listView.adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, chans.mapIndexed { i, c -> "${i + 1}  ${c.name}" }) {
            override fun getItem(pos: Int): String = (if (Channels.isFav(this@LiveTvActivity, chans[pos])) "♥ " else "") + "${pos + 1}  ${chans[pos].name}"
            override fun getView(pos: Int, cv: View?, parent: ViewGroup): View = (super.getView(pos, cv, parent) as TextView).apply {
                setTextColor(if (pos == listView.selectedItemPosition && listView.hasFocus()) 0xFF151A22.toInt() else Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_PX, 28 * S); setPadding(d(26), d(16), d(26), d(16))
                typeface = Fonts.of(pos == listView.selectedItemPosition)
            }
        }
        listView.setOnItemClickListener { _, _, pos, _ -> listBox.visibility = View.GONE; play(pos) }
        listBox.visibility = View.VISIBLE
        listView.setSelection(idx); listView.requestFocus()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (listBox.visibility == View.VISIBLE) {
            if (e.keyCode == KeyEvent.KEYCODE_BACK) { if (e.action == KeyEvent.ACTION_UP) listBox.visibility = View.GONE; return true }
            if (e.keyCode == KeyEvent.KEYCODE_MENU) { if (e.action == KeyEvent.ACTION_DOWN) { val p = listView.selectedItemPosition; if (p >= 0) { heart(p, false); (listView.adapter as? ArrayAdapter<*>)?.notifyDataSetChanged() } }; return true }
            return super.dispatchKeyEvent(e)
        }
        if (e.action == KeyEvent.ACTION_DOWN) when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> { if (chans.isNotEmpty()) play((idx + chans.size - 1) % chans.size); return true }
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> { if (chans.isNotEmpty()) play((idx + 1) % chans.size); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { openList(); return true }
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BOOKMARK -> { heart(idx); return true }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> { chans.getOrNull(idx)?.let { show(title(idx, it)); ui.postDelayed(fade, 4000) }; return true }
        }
        return super.dispatchKeyEvent(e)
    }

    override fun onStop() { super.onStop(); Channels.watching = false; ui.removeCallbacksAndMessages(null); try { (getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).unregisterNetworkCallback(netWatch) } catch (e: Exception) { }; log("closed"); journal.shutdown(); try { wifi?.release() } catch (e: Exception) { }; player?.release(); player = null; finish() }
}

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
import android.util.TypedValue
import android.view.*
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/** One channel from an M3U playlist, with the HTTP headers some streams require. */
data class Channel(val name: String, val group: String, val url: String, val referer: String?, val ua: String?, val genres: List<String> = emptyList()) {
    fun json() = JSONObject().put("n", name).put("g", group).put("u", url).put("r", referer ?: "").put("a", ua ?: "").put("c", genres.joinToString(";"))
    companion object {
        fun of(j: JSONObject) = Channel(j.getString("n"), j.getString("g"), j.getString("u"), j.optString("r").ifEmpty { null }, j.optString("a").ifEmpty { null },
            j.optString("c").split(';').filter { it.isNotBlank() })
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

    fun cached(ctx: Context, anyAge: Boolean = false): List<Channel>? {
        val p = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE)
        if (!anyAge && System.currentTimeMillis() - p.getLong("ch_t", 0) > 12 * 3600_000L) return null
        if (p.getInt("ch_v", 0) < 3 && !anyAge) return null   // old cache without genres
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
        val ok = java.util.Collections.synchronizedList(mutableListOf<Pair<Int, Channel>>())
        val done = AtomicInteger()
        val pool = Executors.newFixedThreadPool(16)
        // second chance with a longer wait: busy servers and the TV's slow Wi-Fi drop many good streams on the first try
        uniq.forEachIndexed { i, c -> pool.execute { if (probe(c) || probe(c, 12000)) ok += i to c; progress(done.incrementAndGet(), uniq.size) } }
        pool.shutdown(); pool.awaitTermination(6, java.util.concurrent.TimeUnit.MINUTES)
        val res = ok.sortedBy { it.first }.map { it.second }.distinctBy { it.group + "|" + it.name }
        list = res; reseed(ctx)
        val a = JSONArray(); res.forEach { a.put(it.json()) }
        ctx.getSharedPreferences("glass", Context.MODE_PRIVATE).edit().putString("ch", a.toString()).putLong("ch_t", System.currentTimeMillis()).putInt("ch_v", 3).apply()
        return res
    }

    /** A stream that failed while watching: skipped until the app restarts (not deleted: a stream often fails just once). */
    fun forget(ctx: Context, c: Channel) {
        list = list.filter { it.url != c.url }
        playing = playing.filter { it.url != c.url }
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
        repeat(4) {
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
                   else s.bufferedReader().use { r -> val sb = StringBuilder(); val buf = CharArray(8192); while (sb.length < cap) { val n = r.read(buf); if (n < 0) break; sb.append(buf, 0, n) }; sb.toString() }   // a raw stream never ends: cap it
        }
        throw RuntimeException("redirects")
    }

    /** Playlist -> (variant playlist) -> first segment must all respond. */
    fun probe(c: Channel, t: Int = 6000): Boolean = try {
        var url = c.url
        var pl = fetch(url, c.referer, c.ua, t); url = finalUrl.get() ?: url
        if (!pl.contains("#EXTM3U")) throw RuntimeException("not a playlist: " + pl.take(40).replace("\n", " ")) else {
            if (pl.contains("#EXT-X-STREAM-INF")) {
                val v = pl.lines().first { it.isNotBlank() && !it.startsWith("#") }.trim()
                url = URL(URL(url), v).toString(); pl = fetch(url, c.referer, c.ua, t); url = finalUrl.get() ?: url
            }
            val seg = pl.lines().firstOrNull { it.isNotBlank() && !it.startsWith("#") }?.trim()
            if (seg == null) false else { fetch(URL(URL(url), seg).toString(), c.referer, c.ua, t, range = true); true }
        }
    } catch (e: Exception) { if (t > 6000) android.util.Log.i("GlassTV", "dead: ${c.name} (${c.group}): ${e.javaClass.simpleName} ${e.message}"); false }

    fun ua(c: Channel) = c.ua ?: DEFAULT_UA
}

/** Full-screen live TV: Up/Down = previous/next channel, OK = channel list, Back = exit. */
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

        val p = ExoPlayer.Builder(this).build()
        p.setVideoSurfaceView(surface)
        p.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                val bad = chans.getOrNull(idx) ?: return
                show("${bad.name}: " + (if (prefsUk()) "недоступний, наступний…" else "недоступен, следующий…"))
                Channels.forget(this@LiveTvActivity, bad)
                if (chans.isEmpty()) { finish(); return }
                idx %= chans.size
                ui.postDelayed({ play(idx) }, 1200)
            }
            override fun onPlaybackStateChanged(s: Int) { if (s == Player.STATE_READY) ui.postDelayed({ banner.animate().alpha(0f).setDuration(400).start() }, 2500) }
        })
        player = p
        idx = intent.getIntExtra("idx", 0).coerceIn(0, maxOf(0, chans.size - 1))
        if (chans.isEmpty()) { finish(); return }
        play(idx)
    }

    private fun prefsUk() = getSharedPreferences("glass", MODE_PRIVATE).getString("lang", "ru") == "uk"

    private fun show(t: String) { banner.text = t; banner.animate().cancel(); banner.alpha = 1f }

    private fun play(i: Int) {
        val c = chans.getOrNull(i) ?: return
        idx = i
        getSharedPreferences("glass", MODE_PRIVATE).edit().putString("ch_last", c.url).apply()
        show(title(i, c))
        val headers = HashMap<String, String>(); c.referer?.let { headers["Referer"] = it }
        val ds = DefaultHttpDataSource.Factory().setUserAgent(Channels.ua(c)).setDefaultRequestProperties(headers)
            .setConnectTimeoutMs(8000).setReadTimeoutMs(8000).setAllowCrossProtocolRedirects(true)
        val item = MediaItem.fromUri(Uri.parse(c.url))
        val src = HlsMediaSource.Factory(ds).setAllowChunklessPreparation(true).createMediaSource(item)
        player?.apply { setMediaSource(src); prepare(); playWhenReady = true }
    }

    private fun title(i: Int, c: Channel) = (if (Channels.isFav(this, c)) "♥ " else "") + "${i + 1}  ${c.name}" +
        if (prefsUk()) "   ·   Меню: ♥ улюблені" else "   ·   Меню: ♥ в любимые"
    /** Menu key: add / remove the channel from the favourites (the ♥ group on top of the channel menu). */
    private fun heart(i: Int, fade: Boolean = true) {
        val c = chans.getOrNull(i) ?: return
        val on = Channels.toggleFav(this, c)
        val uk = prefsUk()
        show((if (on) "♥ " else "") + c.name + ": " + if (on) (if (uk) "додано в улюблені" else "добавлен в любимые") else (if (uk) "прибрано з улюблених" else "убран из любимых"))
        if (fade) ui.postDelayed({ if (idx == i) banner.animate().alpha(0f).setDuration(400).start() }, 2500)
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
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> { chans.getOrNull(idx)?.let { show(title(idx, it)) }; return true }
        }
        return super.dispatchKeyEvent(e)
    }

    override fun onStop() { super.onStop(); player?.release(); player = null; finish() }
}

package com.tilecha.glass

import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.*
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.*
import kotlin.concurrent.thread
import kotlin.math.roundToInt

class MainActivity : Activity() {

    // ---------- data ----------
    data class Item(
        val id: String, val title: String, val sub: String, val desc: String,
        val icon: Int, val tint: Int, val tint2: Int,
        val pkgs: List<String> = emptyList(), val group: String = "Приложение",
        val action: (() -> Unit)? = null
    )

    private val favDefs by lazy { listOf(
        Item("yt", "YouTube", L("SmartTube, без рекламы", "SmartTube, без реклами"), L("YouTube без рекламы и со SponsorBlock: клиент SmartTube, сделанный под пульт.", "YouTube без реклами та зі SponsorBlock: клієнт SmartTube, зроблений під пульт."), R.drawable.ic_yt, 0xFFB8322D.toInt(), 0xFFFF7A6B.toInt(),
            listOf("org.smarttube.stable", "org.smarttube.beta", "com.teamsmart.videomanager.tv", "com.liskovsoft.smarttubetv.beta", "com.liskovsoft.smarttubetv", "com.google.android.youtube.tv")),
        Item("tw", "Twitch", L("Стримы", "Стріми"), L("Twitch на телевизоре: клиент SmartTV for Twitch, управление пультом, без входа в аккаунт.", "Twitch на телевізорі: клієнт SmartTV for Twitch, керування пультом, без входу в акаунт."), R.drawable.ic_tw, 0xFF5B2DA8.toInt(), 0xFFB18CFF.toInt(),
            listOf("com.fgl27.twitch", "tv.twitch.android.app", "tv.twitch.android.viewer")),
        Item("ytm", "YouTube Music", L("Музыка", "Музика"), L("Музыка YouTube.", "Музика YouTube."), R.drawable.ic_ytm, 0xFFA3245A.toInt(), 0xFFFF6FA8.toInt(),
            listOf("app.revanced.android.apps.youtube.music", "com.google.android.apps.youtube.music")),
        Item("sp", "Spotify", L("Музыка", "Музика"), L("Spotify. Управление с телефона через Spotify Connect.", "Spotify. Керування з телефона через Spotify Connect."), R.drawable.ic_sp, 0xFF23784F.toInt(), 0xFF64DC98.toInt(), listOf("com.spotify.tv.android")),
        Item("live", L("ТВ-каналы", "ТБ-канали"), L("Украинские и российские, эфир", "Українські та російські, ефір"), L("Бесплатные открытые трансляции. Показываются только каналы, которые реально работают с этого телевизора. Вверх/вниз: переключение, OK: список.", "Безкоштовні відкриті трансляції. Показуються лише канали, які справді працюють з цього телевізора. Вгору/вниз: перемикання, OK: список."), R.drawable.ic_iptv, 0xFF0F7D70.toInt(), 0xFF46E3C8.toInt(),
            listOf("com.tilecha.glass")) { openChannels() },
        Item("mp", L("Медиаплеер", "Медіаплеєр"), L("VLC: видео с USB и из сети", "VLC: відео з USB і з мережі"), L("Свои фильмы с флешки или из сетевой папки: MKV, HEVC, субтитры, выбор дорожек.", "Свої фільми з флешки або з мережевої теки: MKV, HEVC, субтитри, вибір доріжок."), R.drawable.ic_mp, 0xFFB88A12.toInt(), 0xFFFFD66E.toInt(),
            listOf("org.videolan.vlc", "com.cvte.tv.media")),
        Item("fl", L("Проводник", "Провідник"), L("Файлы на USB и в сети", "Файли на USB і в мережі"), L("Флешки и сетевые папки.", "Флешки та мережеві теки."), R.drawable.ic_fl, 0xFF8B5A2E.toInt(), 0xFFE7A86D.toInt(),
            listOf("me.zhanghai.android.files", "com.lonelycatgames.Xplore", "com.cvte.tv.media")),
        Item("ml", "Moonlight", L("Игры с ПК по Wi-Fi", "Ігри з ПК через Wi-Fi"), L("Стрим игр с ПК. На компьютере должен работать Sunshine.", "Стрім ігор з ПК. На комп'ютері має працювати Sunshine."), R.drawable.ic_ml, 0xFF2462C9.toInt(), 0xFF72B0FF.toInt(), listOf("com.limelight")),
        Item("rz", "HDrezka", L("Фильмы и сериалы", "Фільми та серіали"), L("Кино и сериалы.", "Кіно та серіали."), R.drawable.ic_rz, 0xFFB4501A.toInt(), 0xFFFF9A5C.toInt(), listOf("to.pda.falcofemoralis.hdrezkaapp", "io.fournkoner.hdrezka")),
        Item("ax", "Anixart", L("Аниме", "Аніме"), L("Аниме.", "Аніме."), R.drawable.ic_ax, 0xFF6A2FB0.toInt(), 0xFFC39BFF.toInt(), listOf("com.swiftsoft.anixartd"))
    ) }

    private val svcDefs by lazy { listOf(
        Item("ai", L("ИИ-ассистент", "ШІ-асистент"), L("Gemini · вопросы и управление ТВ", "Gemini · питання й керування ТБ"), L("Отвечает на вопросы и сам управляет телевизором: открывает приложения, включает видео и каналы. Микрофон на пульте открывает его поверх любого приложения.", "Відповідає на питання й сам керує телевізором: відкриває застосунки, вмикає відео й канали. Мікрофон на пульті відкриває його поверх будь-якого застосунку."), R.drawable.ic_ai, 0xFF8A2F9E.toInt(), 0xFFE59BFF.toInt(), group = L("Сервис", "Сервіс")) { openAi(false) },
        Item("vpn", "VPN", L("Proton VPN · бесплатно, без лимита", "Proton VPN · безкоштовно, без ліміту"), L("Proton VPN: бесплатный тариф без ограничения трафика.", "Proton VPN: безкоштовний тариф без обмеження трафіку."), R.drawable.ic_vpn, 0xFF3D4A5C.toInt(), 0xFFA9BBD6.toInt(), listOf("ch.protonvpn.android"), group = L("Сервис", "Сервіс")),
        Item("store", L("Магазин", "Магазин"), L("Установка приложений", "Встановлення застосунків"), L("Магазин приложений.", "Магазин застосунків."), R.drawable.ic_store, 0xFF3F4FB8.toInt(), 0xFF93A2FF.toInt(), listOf("com.aurora.store", "com.android.vending"), group = L("Сервис", "Сервіс"))
    ) }

    private val tvDefs by lazy { listOf(
        Item("src", L("Источник сигнала", "Джерело сигналу"), L("HDMI, антенна, USB", "HDMI, антена, USB"), L("Меню выбора входа телевизора.", "Меню вибору входу телевізора."), R.drawable.ic_hdmi, 0, 0, group = L("ТВ", "ТБ")) { openSource() },
        Item("tvset", L("Настройки ТВ", "Налаштування ТБ"), L("Изображение, звук, система", "Зображення, звук, система"), L("Системные настройки телевизора.", "Системні налаштування телевізора."), R.drawable.ic_pic, 0, 0, group = L("ТВ", "ТБ")) { if (!startComp("com.cvte.settings", "com.cvte.settings.Settings")) openAny(listOf(Intent(android.provider.Settings.ACTION_SETTINGS))) },
        Item("net", L("Сеть", "Мережа"), L("Wi-Fi или кабель", "Wi-Fi або кабель"), L("Выбор Wi-Fi сети или проводного подключения.", "Вибір Wi-Fi мережі або дротового підключення."), R.drawable.ic_wifi, 0, 0, group = L("ТВ", "ТБ")) { openNetwork() }
    ) }

    private val actDefs by lazy { listOf(
        Item("search", L("Поиск", "Пошук"), L("В интернете", "В інтернеті"), L("Поиск в интернете или адрес сайта.", "Пошук в інтернеті або адреса сайту."), R.drawable.ic_search, 0, 0, group = L("Действие", "Дія")) { openSearch() },
        Item("bg", L("Фон", "Фон"), "", L("Смена фонового пейзажа.", "Зміна фонового пейзажу."), R.drawable.ic_image, 0, 0, group = L("Действие", "Дія")) { openWallpapers() },
        Item("saver", L("Заставка", "Заставка"), L("Часы как DVD", "Годинник як DVD"), L("Заставка с летающими часами.", "Заставка з літаючим годинником."), R.drawable.ic_clock, 0, 0, group = L("Действие", "Дія")) { showSaver() },
        Item("dns", L("Блокировки", "Блокування"), "AdGuard DNS", L("Реклама и трекеры блокируются DNS-фильтром на самом телевизоре.", "Реклама й трекери блокуються DNS-фільтром на самому телевізорі."), R.drawable.ic_shield, 0, 0, group = L("Действие", "Дія")) { toast(dnsStatus()) },
        Item("tasks", L("Диспетчер", "Диспетчер"), L("Нагрузка и процессы", "Навантаження і процеси"), L("Что сейчас грузит телевизор: процессор, память, запущенные процессы. Можно закрыть лишнее.", "Що зараз навантажує телевізор: процесор, пам'ять, запущені процеси. Можна закрити зайве."), R.drawable.ic_pulse, 0, 0, group = L("Действие", "Дія")) { startActivity(Intent(this, TaskActivity::class.java)) },
        Item("set", L("Настройки", "Налаштування"), L("Лаунчер", "Лаунчер"), L("Язык, фон, город погоды, часы, заставка, стекло, ключ ИИ.", "Мова, фон, місто погоди, годинник, заставка, скло, ключ ШІ."), R.drawable.ic_gear, 0, 0, group = L("Действие", "Дія")) { openSettings() }
    ) }

    private val cities by lazy { listOf(
        Triple(L("Киев", "Київ"), 50.45, 30.52), Triple(L("Львов", "Львів"), 49.84, 24.03), Triple(L("Одесса", "Одеса"), 46.48, 30.73)
    ) }

    // ---------- state ----------
    private lateinit var prefs: SharedPreferences
    private var S = 1f
    private fun d(v: Number) = (v.toFloat() * S).roundToInt()
    private val lang get() = prefs.getString("lang", "ru") ?: "ru"
    fun L(ru: String, uk: String) = when (lang) { "uk" -> uk; "en" -> En.t(ru); else -> ru }
    private lateinit var dlg: GlassDialog
    private lateinit var searchBar: Tile
    private var lastFav: Tile? = null
    private val ease = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var bgView: ImageView
    private lateinit var timeTv: TextView
    private lateinit var dateTv: TextView
    private lateinit var heroBox: LinearLayout
    private lateinit var kickTv: TextView
    private lateinit var titleTv: TextView
    private lateinit var subTv: TextView
    private lateinit var descTv: TextView
    private lateinit var scroll: ScrollView
    private lateinit var rows: LinearLayout
    private lateinit var wxChip: Tile
    private lateinit var netChip: Tile
    private lateinit var vpnDot: ImageView
    private var vpnOn: Boolean? = null
    private lateinit var toastTv: TextView
    private lateinit var foot: TextView
    private lateinit var launchView: FrameLayout
    private lateinit var saver: SaverView
    private val tiles = mutableListOf<Tile>()
    private var weather = ""
    private var deep = false
    private var firstFav: Tile? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        // Right after power-on Android starts HOME while user storage is still locked: only direct-boot-aware launchers
        // qualify, so without this the stock launcher came up first. We show the boot screen until storage unlocks.
        val um = getSystemService(android.os.UserManager::class.java)
        if (!um.isUserUnlocked) {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            setContentView(BootView(this))
            val wait = object : Runnable { override fun run() { if (um.isUserUnlocked) recreate() else ui.postDelayed(this, 200) } }
            ui.postDelayed(wait, 200)
            return
        }
        start()
    }

    private fun start() {
        prefs = getSharedPreferences("glass", MODE_PRIVATE)
        applyGlassPref()
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        val dm = resources.displayMetrics
        val sw = maxOf(dm.widthPixels, dm.heightPixels); val sh = minOf(dm.widthPixels, dm.heightPixels)
        S = sw / 1920f
        Backdrop.build(sw, sh, Themes.current(prefs)); builtKey = Themes.key(prefs)
        buildUi()
        ui.post(clockTick)
        refreshWeather()
        AiSession.init(this)
        // opened from the stock launcher: Glass is the launcher again; otherwise make sure the stock one is not running
        if (LauncherMode.isStock(this)) LauncherMode.toGlass(this) else thread { LauncherMode.stopStock(this) }
        if (!prefs.getBoolean("setup_done", false) && !prefs.getBoolean("setup_offered", false) && !Installer.installed(this, "org.smarttube.stable")) {
            prefs.edit().putBoolean("setup_offered", true).apply()
            ui.postDelayed({ startActivity(Intent(this, SetupActivity::class.java)) }, 1500)
        }
    }

    // ---------- layout ----------
    private fun tv(size: Number, bold: Boolean = false, color: Int = Color.WHITE): TextView = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat() * S)
        setTextColor(color)
        typeface = Fonts.of(bold)
        setShadowLayer(8 * S, 0f, 1 * S, 0x66000000)
        includeFontPadding = false
    }

    private fun abs(v: View, x: Int, y: Int, w: Int = ViewGroup.LayoutParams.WRAP_CONTENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT) {
        root.addView(v, FrameLayout.LayoutParams(w, h).apply { leftMargin = x; topMargin = y })
    }

    private fun buildUi() {
        root = FrameLayout(this).apply { clipChildren = false }
        setContentView(root)
        bgView = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_XY; setImageBitmap(Backdrop.sharp) }
        root.addView(bgView, FrameLayout.LayoutParams(-1, -1))
        GlassGL.ownerRoot = window.decorView
        pushScene()

        // header
        timeTv = tv(60, true); dateTv = tv(22, color = 0xCCFFFFFF.toInt())
        abs(timeTv, d(96), d(46)); abs(dateTv, d(96), d(118))
        val search = Tile(this, Tile.Kind.BAR, S).apply {
            title = L("Поиск в интернете или адрес сайта", "Пошук в інтернеті або адреса сайту"); icon = getDrawable(R.drawable.ic_search)
            onFocus = { hero(Item("web", L("Браузер", "Браузер"), L("Поиск или адрес сайта", "Пошук або адреса сайту"), L("OK: ввести запрос или адрес. Страница откроется в браузере, реклама режется DNS-фильтром.", "OK: ввести запит або адресу. Сторінка відкриється в браузері, реклама ріжеться DNS-фільтром."), R.drawable.ic_br, 0, 0, group = L("Строка вверху", "Рядок угорі")), 0) }
            setOnClickListener { openSearch() }
        }
        abs(search, d(390), d(66), d(640), d(64)); tiles += search; searchBar = search
        wxChip = chip(R.drawable.ic_cloud, "…") { toast(if (weather.isEmpty()) L("Погода загружается", "Погода завантажується") else "${city().first}: $weather") }
        netChip = chip(R.drawable.ic_wifi, netLabel()) { openNetwork() }
        val gear = chip(R.drawable.ic_gear, "") { openSettings() }
        val chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL; clipChildren = false }
        // tiny VPN state mark: green shield = VPN on, faint = off
        vpnDot = ImageView(this).apply { setImageDrawable(getDrawable(R.drawable.ic_shield)); scaleType = ImageView.ScaleType.FIT_CENTER }
        chips.addView(vpnDot, LinearLayout.LayoutParams(d(26), d(26)).apply { rightMargin = d(18) })
        listOf(wxChip, netChip, gear).forEachIndexed { i, t ->
            chips.addView(t, LinearLayout.LayoutParams(if (t.title.isEmpty()) d(64) else ViewGroup.LayoutParams.WRAP_CONTENT, d(64)).apply { if (i > 0) leftMargin = d(16) })
        }
        root.addView(chips, FrameLayout.LayoutParams(-2, d(64)).apply { gravity = Gravity.END or Gravity.TOP; topMargin = d(66); rightMargin = d(96) })

        // hero
        heroBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        kickTv = tv(20, true, 0xBFFFFFFF.toInt()); titleTv = tv(88, true); subTv = tv(28, true, 0xE6FFFFFF.toInt())
        descTv = tv(24, color = 0xE6FFFFFF.toInt()).apply { maxLines = 3; setLineSpacing(0f, 1.3f) }
        heroBox.addView(kickTv); heroBox.addView(titleTv, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(6) })
        heroBox.addView(subTv, LinearLayout.LayoutParams(-2, -2).apply { topMargin = d(12) })
        heroBox.addView(descTv, LinearLayout.LayoutParams(d(860), -2).apply { topMargin = d(18) })
        abs(heroBox, d(96), d(190))

        // rows
        scroll = object : ScrollView(this) {
            override fun onScrollChanged(l: Int, t: Int, ol: Int, ot: Int) { super.onScrollChanged(l, t, ol, ot); invalidateTiles() }
            // we scroll ourselves (see scrollToRow), no auto-jumps on focus
            override fun computeScrollDeltaToGetChildRectOnScreen(r: android.graphics.Rect?): Int = 0
            override fun dispatchDraw(c: android.graphics.Canvas) {
                c.save(); c.clipRect(scrollX, scrollY, scrollX + width, scrollY + height); super.dispatchDraw(c); c.restore()
            }
        }.apply { isVerticalScrollBarEnabled = false; clipChildren = true; clipToPadding = true; isSmoothScrollingEnabled = true; overScrollMode = View.OVER_SCROLL_NEVER; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(d(40)) }
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(0, d(440), 0, d(120)) }
        scroll.addView(rows)
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1).apply { topMargin = d(170) })

        // footer
        foot = tv(19, color = 0xB3FFFFFF.toInt()).apply { text = L("OK: открыть  ·  Назад: к началу  ·  Меню: настройки лаунчера", "OK: відкрити  ·  Назад: на початок  ·  Меню: налаштування лаунчера") }
        foot.visibility = View.GONE
        root.addView(foot, FrameLayout.LayoutParams(-2, -2).apply { gravity = Gravity.BOTTOM or Gravity.START; leftMargin = d(96); bottomMargin = d(34) })

        // overlays
        toastTv = tv(22, true, 0xFF111111.toInt()).apply {
            background = GradientDrawable().apply { setColor(0xF2F4F1EA.toInt()); cornerRadius = 16 * S }
            setPadding(d(30), d(18), d(30), d(18)); alpha = 0f; setShadowLayer(0f, 0f, 0f, 0)
        }
        root.addView(toastTv, FrameLayout.LayoutParams(-2, -2).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; bottomMargin = d(110) })
        launchView = FrameLayout(this).apply { visibility = View.GONE }
        root.addView(launchView, FrameLayout.LayoutParams(-1, -1))
        dlg = GlassDialog(this, S).apply {
            onOpened = { blockBehind(true) }
            // the tile the menu was opened from may be gone (rows rebuilt meanwhile): then the first favourite takes the focus
            onClosed = { blockBehind(false); root.post { if (!dlg.isOpen && lostFocus()) { curRow = 0; animScroll(scroll, 0, false); toFav() } } }
        }
        root.addView(dlg, FrameLayout.LayoutParams(-1, -1))
        saver = SaverView(this, S).apply { visibility = View.GONE }
        root.addView(saver, FrameLayout.LayoutParams(-1, -1))

        fillRows()
    }

    private fun chip(icon: Int, label: String, click: () -> Unit) = Tile(this, Tile.Kind.CHIP, S).apply {
        title = label; this.icon = getDrawable(icon); setOnClickListener { click() }
        onFocus = { hero(Item("chip", if (icon == R.drawable.ic_cloud) L("Погода", "Погода") else if (icon == R.drawable.ic_wifi) L("Сеть", "Мережа") else L("Настройки", "Налаштування"), title, when (icon) {
            R.drawable.ic_cloud -> L("Погода по данным Open-Meteo. Город меняется в настройках.", "Погода за даними Open-Meteo. Місто змінюється в налаштуваннях.")
            R.drawable.ic_wifi -> L("OK: выбрать Wi-Fi сеть или кабель. ", "OK: вибрати Wi-Fi мережу або кабель. ") + dnsStatus()
            else -> L("Настройки лаунчера: язык, фон, город, часы, заставка, стекло, ИИ. Настройки ТВ: ряд «Телевизор».", "Налаштування лаунчера: мова, фон, місто, годинник, заставка, скло, ШІ. Налаштування ТБ: ряд «Телевізор».")
        }, icon, 0, 0, group = L("Статус", "Статус")), 0) }
        tiles += this
    }

    private fun installed(p: String) = try { packageManager.getPackageInfo(p, 0); packageManager.getApplicationEnabledSetting(p) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER } catch (e: Exception) { false }
    private fun firstInstalled(item: Item) = item.pkgs.firstOrNull { installed(it) }

    private fun fillRows() {
        lastFav = null   // it belongs to the rows being thrown away: focusing it left the user stuck on the search bar
        rows.removeAllViews(); tiles.removeAll { it.kind != Tile.Kind.CHIP && it.kind != Tile.Kind.BAR }
        // favourites
        val favs = favDefs.filter { firstInstalled(it) != null }
        addRow(L("Избранное", "Обране"), favs.mapIndexed { i, it -> makeTile(it, Tile.Kind.FAV, if (i < 9) "${i + 1}" else "") }, d(280), d(168), 0)
        // services
        addRow(L("Сервисы", "Сервіси"), svcDefs.map { makeTile(it, Tile.Kind.WIDE) }, d(556), d(120), 1)
        // apps: only the ones pinned to home (all by default) + "All apps"
        val shown = homeApps()
        addRow(L("Приложения", "Застосунки"), shown.map { (pkg, label) -> appTile(pkg, label) } + listOf(Tile(this, Tile.Kind.SMALL, S).apply {
            title = L("Все приложения", "Усі застосунки"); icon = getDrawable(R.drawable.ic_grid); tint = 0xFF4F5562.toInt()
            onFocus = { hero(Item("all", title, L("Список, удаление, главный экран", "Список, видалення, головний екран"), L("Все установленные приложения. В списке можно добавить приложение на главный экран, убрать его или удалить.", "Усі встановлені застосунки. У списку можна додати застосунок на головний екран, прибрати його або видалити."), 0, 0, 0, group = L("Приложения", "Застосунки")), 2) }
            setOnClickListener { openAllApps() }
            tiles += this
        }), d(280), d(120), 2)
        addRow(L("Телевизор", "Телевізор"), tvDefs.map { makeTile(it, Tile.Kind.SMALL) }, d(280), d(120), 3)
        addRow(L("Быстрые действия", "Швидкі дії"), actDefs.map { makeTile(it, Tile.Kind.SMALL) }, d(280), d(120), 4)
        firstFav = (rows.getChildAt(0) as? ViewGroup)?.let { findFirstTile(it) }
        firstFav?.requestFocus()
    }

    private fun knownPkgs() = (favDefs + svcDefs).flatMap { it.pkgs }.toSet() + setOf(packageName)
    private fun otherApps() = launchables().filter { it.first !in knownPkgs() }
    private fun hiddenSet(): MutableSet<String> = HashSet(prefs.getStringSet("hidden_apps", emptySet()) ?: emptySet())
    private fun homeApps() = otherApps().filter { it.first !in hiddenSet() }

    private fun appTile(pkg: String, label: String) = Tile(this, Tile.Kind.SMALL, S).apply {
        title = label; sub = ""; iconIsGlyph = false
        icon = try { packageManager.getApplicationIcon(pkg) } catch (e: Exception) { null }
        tint = 0xFF4F5562.toInt()
        onFocus = { hero(Item(pkg, label, L("Приложение", "Застосунок"), L("OK: открыть  ·  Меню: убрать с главного или удалить", "OK: відкрити  ·  Меню: прибрати з головного або видалити"), 0, 0, 0, listOf(pkg), group = L("Приложение", "Застосунок")), 2) }
        setOnClickListener { launchPkg(pkg, this, 0xFF2A3A44.toInt(), label) }
        tag2 = Item(pkg, label, "", "", 0, 0, 0, listOf(pkg))
        setOnLongClickListener { appMenu(pkg, label); true }
        tiles += this
    }

    private fun appMenu(pkg: String, label: String) {
        val hidden = hiddenSet()
        val onHome = pkg !in hidden
        val canPin = otherApps().any { it.first == pkg }
        val opts = mutableListOf(L("Открыть", "Відкрити"))
        if (canPin) opts += if (onHome) L("Убрать с главного экрана", "Прибрати з головного екрана") else L("Добавить на главный экран", "Додати на головний екран")
        opts += L("Удалить приложение", "Видалити застосунок")
        dlg.menu(label, opts) { w ->
            when (opts[w]) {
                opts[0] -> launchPkg(pkg, null, 0, label)
                L("Удалить приложение", "Видалити застосунок") -> uninstall(pkg)
                else -> {
                    if (onHome) hidden += pkg else hidden -= pkg
                    prefs.edit().putStringSet("hidden_apps", hidden).apply(); fillRows()
                    toast(if (onHome) L("$label убрано с главного экрана", "$label прибрано з головного екрана") else L("$label на главном экране", "$label на головному екрані"))
                }
            }
        }
    }

    private fun uninstall(pkg: String) {
        val sys = try { (packageManager.getApplicationInfo(pkg, 0).flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 } catch (e: Exception) { false }
        if (sys) { toast(L("Системное приложение: удалить нельзя", "Системний застосунок: видалити не можна")); return }
        try { startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (e: Exception) { toast(L("Не удалось открыть удаление", "Не вдалося відкрити видалення")) }
    }

    private fun openAllApps() {
        val all = launchables().filter { it.first != packageName }
        val hidden = hiddenSet(); val known = knownPkgs()
        val labels = all.map { (p, l) -> if (p in known) "$l  ·  " + L("в Избранном", "в Обраному") else if (p in hidden) l else "$l  ·  " + L("на главном", "на головному") }
        dlg.menu(L("Все приложения", "Усі застосунки"), labels) { w -> appMenu(all[w].first, all[w].second) }
    }

    private fun findFirstTile(g: ViewGroup): Tile? {
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c is Tile) return c
            if (c is ViewGroup) findFirstTile(c)?.let { return it }
        }
        return null
    }

    private fun launchables(): List<Pair<String, String>> {
        val pm = packageManager
        val out = LinkedHashMap<String, String>()
        for (cat in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            val q = Intent(Intent.ACTION_MAIN).addCategory(cat)
            for (r in pm.queryIntentActivities(q, 0)) {
                val p = r.activityInfo.packageName
                if (p.startsWith("com.cvte") || p.startsWith("com.mediatek") || p == "com.android.settings") continue
                if (!out.containsKey(p)) out[p] = r.loadLabel(pm).toString()
            }
        }
        return out.entries.map { it.key to it.value }.sortedBy { it.second.lowercase() }
    }

    private fun makeTile(it: Item, kind: Tile.Kind, hot: String = "") = Tile(this, kind, S).apply {
        title = it.title; sub = if (it.id == "bg") themeName() else it.sub
        icon = getDrawable(it.icon); tint = if (it.tint != 0) it.tint else 0xFF4F5562.toInt(); tint2 = if (it.tint2 != 0) it.tint2 else Color.WHITE
        hotkey = hot; tag2 = it
        if (it.id == "vpn" && !installed("ch.protonvpn.android")) sub = L("Не установлен", "Не встановлено")
        val rowIdx = when { kind == Tile.Kind.FAV -> 0; kind == Tile.Kind.WIDE -> 1; it in tvDefs -> 3; else -> 4 }
        onFocus = { t -> if (kind == Tile.Kind.FAV) lastFav = t; hero(it, rowIdx) }
        setOnClickListener { _ ->
            if (it.action != null) it.action.invoke()
            else firstInstalled(it)?.let { p -> launchPkg(p, this, it.tint, it.title) } ?: toast(L("${it.title}: приложение не установлено", "${it.title}: застосунок не встановлено"))
        }
        tiles += this
    }

    private fun addRow(name: String, items: List<Tile>, w: Int, h: Int, idx: Int) {
        if (items.isEmpty()) return
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        box.addView(tv(24, true, 0xD9FFFFFF.toInt()).apply { text = name }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = d(96); bottomMargin = d(14) })
        val hs = object : HorizontalScrollView(this) {
            override fun onScrollChanged(l: Int, t: Int, ol: Int, ot: Int) { super.onScrollChanged(l, t, ol, ot); invalidateTiles() }
            // the focused tile always slides fully into view (with room for its focus scale), with our own easing
            override fun computeScrollDeltaToGetChildRectOnScreen(r: android.graphics.Rect?): Int {
                if (r == null || childCount == 0 || width == 0) return 0
                val pad = d(112)
                val cur = (getTag(R.id.glass_anim) as? Int) ?: scrollX
                val target = when {
                    r.left < cur + pad -> r.left - pad
                    r.right > cur + width - pad -> r.right - width + pad
                    else -> return 0
                }
                val max = maxOf(0, getChildAt(0).width + paddingLeft + paddingRight - width)
                animScroll(this, target.coerceIn(0, max), true)
                return 0
            }
            override fun dispatchDraw(c: android.graphics.Canvas) {
                c.save(); c.clipRect(scrollX, scrollY, scrollX + width, scrollY + height); super.dispatchDraw(c); c.restore()
            }
        }.apply { isHorizontalScrollBarEnabled = false; clipChildren = false; clipToPadding = false; overScrollMode = View.OVER_SCROLL_NEVER; setPadding(d(96), d(14), d(96), d(14)); isSmoothScrollingEnabled = true }
        val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        items.forEachIndexed { i, t -> line.addView(t, LinearLayout.LayoutParams(w, h).apply { if (i > 0) leftMargin = d(28) }) }
        hs.addView(line)
        box.addView(hs)
        rows.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = d(10) })
        box.tag = idx
    }

    private fun invalidateTiles() {
        for (t in tiles) t.invalidate()
        // also tiles outside the rows (header chips, search bar, dialogs)
        fun walk(v: View) { if (v is Tile) v.invalidate(); if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i)) }
        walk(window.decorView)
    }

    /** Eased scroll (the stock smooth scroll is a short linear jump). The target is kept in a tag so quick presses chain. */
    private fun animScroll(v: View, to: Int, horizontal: Boolean) {
        (v.getTag(R.id.glass_anim_obj) as? android.animation.Animator)?.cancel()
        val from = if (horizontal) v.scrollX else v.scrollY
        if (from == to) { v.setTag(R.id.glass_anim, null); return }
        v.setTag(R.id.glass_anim, to)
        val a = ValueAnimator.ofInt(from, to).apply {
            duration = if (horizontal) 340 else 460
            interpolator = ease
            addUpdateListener { val x = it.animatedValue as Int; if (horizontal) v.scrollTo(x, v.scrollY) else v.scrollTo(v.scrollX, x) }
            addListener(object : android.animation.AnimatorListenerAdapter() { override fun onAnimationEnd(an: android.animation.Animator) { if (v.getTag(R.id.glass_anim_obj) === an) v.setTag(R.id.glass_anim, null) } })
        }
        v.setTag(R.id.glass_anim_obj, a)
        a.start()
    }

    // ---------- hero ----------
    private fun hero(it: Item, row: Int) {
        kickTv.text = if (it.group == "Приложение") L("Приложение", "Застосунок") else it.group; titleTv.text = it.title
        subTv.text = it.sub; descTv.text = it.desc
        subTv.visibility = if (it.sub.isEmpty()) View.GONE else View.VISIBLE
        setDeep(row >= 2); scrollToRow(row)
        if (!deep) {
            heroBox.animate().cancel()
            heroBox.alpha = 0.15f; heroBox.translationX = -d(10).toFloat(); heroBox.translationY = 0f
            heroBox.animate().alpha(1f).translationX(0f).setDuration(380).setInterpolator(ease).start()
        }
    }

    private var curRow = -1
    private fun setDeep(v: Boolean) {
        if (v != deep) {
            deep = v
            heroBox.animate().alpha(if (v) 0f else 1f).translationY(if (v) -d(40).toFloat() else 0f).setDuration(420).setInterpolator(ease).start()
        }
    }

    /** Eased scroll instead of animating padding: no re-layout per frame. */
    private fun scrollToRow(row: Int) {
        if (row == curRow) return
        curRow = row
        val target = if (row < 2) 0 else (rows.getChildAt(row)?.top ?: 0) - d(30)
        animScroll(scroll, maxOf(0, target), false)
    }
    /** Nothing useful has the focus: none at all, or a scroll container that took it when its tile was removed. */
    private fun lostFocus() = (currentFocus as? Tile)?.isAttachedToWindow != true
    /** Focus to the favourite the user came from, if it is still on screen, else the first one. */
    private fun toFav() { (lastFav?.takeIf { it.isAttachedToWindow } ?: firstFav)?.requestFocus() }
    private fun toTop() { curRow = 0; animScroll(scroll, 0, false); toFav() }

    // ---------- actions ----------
    private fun launchPkg(pkg: String, from: View?, color: Int, label: String) {
        val pm = packageManager
        if (pkg in GlassAccess.stockLaunchers(this)) { LauncherMode.toStock(this) { }; return }
        val i = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
        if (i == null) { toast(L("$label: не удалось открыть", "$label: не вдалося відкрити")); return }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        playLaunch(from, color, label) { try { startActivity(i) } catch (e: Exception) { toast(L("$label: ошибка запуска", "$label: помилка запуску")) } }
    }

    private fun playLaunch(from: View?, color: Int, label: String, then: () -> Unit) {
        if (from == null || prefs.getInt("anim", 0) == 1) { then(); return }
        launchView.removeAllViews()
        launchView.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(color, 0xFF07080A.toInt())).apply { gradientType = GradientDrawable.RADIAL_GRADIENT; gradientRadius = 1400 * S; cornerRadius = 20 * S }
        val name = tv(68, true).apply { text = label }
        launchView.addView(name, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        val loc = IntArray(2); from.getLocationOnScreen(loc)
        val W = root.width.toFloat(); val H = root.height.toFloat()
        launchView.pivotX = 0f; launchView.pivotY = 0f
        launchView.scaleX = from.width * from.scaleX / W; launchView.scaleY = from.height * from.scaleY / H
        launchView.translationX = loc[0].toFloat(); launchView.translationY = loc[1].toFloat()
        launchView.alpha = 1f; launchView.visibility = View.VISIBLE
        launchView.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f).setDuration(460).setInterpolator(ease).withEndAction {
            then()
            ui.postDelayed({ launchView.visibility = View.GONE }, 1200)
        }.start()
    }

    private fun startComp(pkg: String, cls: String): Boolean = try {
        startActivity(Intent().setClassName(pkg, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (e: Exception) { false }

    /** First of the intents that opens (screens differ between phones, Android TV and TV-box firmwares). */
    private fun openAny(list: List<Intent>): Boolean {
        for (i in list) try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true } catch (e: Exception) { }
        toast(L("На этом устройстве такого экрана нет", "На цьому пристрої такого екрана немає")); return false
    }
    private fun comp(pkg: String, cls: String) = Intent().setClassName(pkg, cls)

    /** The plain Android screens, also on TV boxes whose own settings hide them (developer options, build number). */
    private fun openAndroidMenu() {
        val dev = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE}"
        dlg.menu(L("Система Android", "Система Android") + " · " + dev, listOf(
            L("Настройки Android", "Налаштування Android"),
            L("Об устройстве (там «Номер сборки»: 7 раз OK = режим разработчика)", "Про пристрій (там «Номер збірки»: 7 разів OK = режим розробника)"),
            L("Для разработчиков (отладка по USB и по сети)", "Для розробників (налагодження по USB і по мережі)"),
            L("Обновление системы", "Оновлення системи"))) { c ->
            when (c) {
                0 -> openAny(listOf(comp("com.android.tv.settings", "com.android.tv.settings.MainSettings"), comp("com.android.settings", "com.android.settings.Settings"), Intent(android.provider.Settings.ACTION_SETTINGS)))
                1 -> openAny(listOf(comp("com.android.tv.settings", "com.android.tv.settings.about.AboutActivity"), Intent(android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS),
                    comp("com.android.settings", "com.android.settings.Settings\$MyDeviceInfoActivity"), comp("com.android.settings", "com.android.settings.Settings\$DeviceInfoSettingsActivity")))
                2 -> openAny(listOf(Intent(android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
                    comp("com.android.tv.settings", "com.android.tv.settings.system.development.DevelopmentActivity"),
                    comp("com.android.settings", "com.android.settings.Settings\$DevelopmentSettingsDashboardActivity"),
                    comp("com.android.settings", "com.android.settings.Settings\$DevelopmentSettingsActivity"),
                    comp("com.android.settings", "com.android.settings.DevelopmentSettings")))
                3 -> openAny(listOf(Intent("android.settings.SYSTEM_UPDATE_SETTINGS"), comp("com.android.tv.settings", "com.android.tv.settings.about.SystemUpdateActivity")))
            }
        }
    }

    private fun openSource() {
        if (startComp("com.cvte.tv.setting", "com.cvte.tv.setting.TvSettingActivity")) return
        val i = packageManager.getLaunchIntentForPackage("com.cvte.tv.setting")
        if (i != null) startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) else toast(L("Меню источников не найдено", "Меню джерел не знайдено"))
    }

    private fun openNetwork() {
        if (startComp("com.cvte.settings", "com.cvte.settings.Settings\$NetworkSettings")) return
        if (startComp("com.cvte.settings", "com.cvte.settings.Settings\$WifiSettings")) return
        try { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { toast(L("Настройки сети не найдены", "Налаштування мережі не знайдено")) }
    }

    private fun openUrl(u: String) {
        val uri = Uri.parse(u)
        val i = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        browserPkg()?.let { i.setPackage(it) }
        try { startActivity(i) } catch (e: Exception) {
            try { startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e2: Exception) { toast(L("Браузер не найден", "Браузер не знайдено")) }
        }
    }

    private val browsers = listOf("com.phlox.tvwebbrowser", "org.mozilla.tv.firefox", "com.tcl.browser", "com.android.chrome", "org.mozilla.firefox")
    private fun browserPkg() = browsers.firstOrNull { installed(it) }

    private fun openSearch() {
        dlg.input(L("Поиск", "Пошук"), L("Запрос или адрес сайта", "Запит або адреса сайту"), "", L("Открыть", "Відкрити"), L("Отмена", "Скасувати"), uri = true) { go(it) }
    }

    private fun go(q0: String) {
        val q = q0.trim(); if (q.isEmpty()) return
        val looksUrl = !q.contains(' ') && Regex("^[\\w.-]+\\.[a-zа-я]{2,}(/.*)?$", RegexOption.IGNORE_CASE).matches(q.removePrefix("https://").removePrefix("http://"))
        openUrl(if (looksUrl) (if (q.startsWith("http")) q else "https://$q") else "https://www.google.com/search?q=" + Uri.encode(q))
    }

    private var builtKey = ""
    private var cityKey: String? = null
    private fun themeName(i: Int = prefs.getInt("theme", 0)) = (if (prefs.getString("wall_img", "").isNullOrBlank()) THEMES[i % THEMES.size].name else "Своя картинка").let { if (lang == "en") En.t(it) else it }
    private fun openWallpapers() { dlg.close(); startActivity(Intent(this, WallpaperActivity::class.java)) }
    private fun cycleTheme() {
        val t = (prefs.getInt("theme", 0) + 1) % THEMES.size
        prefs.edit().putInt("theme", t).remove("wall_img").apply()
        rebuildBackdrop(); toast(L("Фон: ", "Фон: ") + themeName())
        fillRows()
    }

    private fun rebuildBackdrop() {
        Backdrop.build(Backdrop.w, Backdrop.h, Themes.current(prefs)); builtKey = Themes.key(prefs)
        bgView.setImageBitmap(Backdrop.sharp); pushScene(); invalidateTiles()
    }

    private fun city(): Triple<String, Double, Double> {
        val n = prefs.getString("city_name", null)
        if (!n.isNullOrBlank()) return Triple(n, prefs.getString("city_lat", "0")!!.toDouble(), prefs.getString("city_lon", "0")!!.toDouble())
        return cities[prefs.getInt("city", 0).coerceIn(0, cities.size - 1)]
    }

    /** Weather city: the three presets or any place found by name (Open-Meteo geocoding). The clock follows its time zone. */
    private fun openCityMenu() {
        val items = cities.map { it.first } + L("🔍 Найти город по названию…", "🔍 Знайти місто за назвою…")
        dlg.menu(L("Город погоды", "Місто погоди"), items) { i ->
            if (i < cities.size) {
                prefs.edit().putInt("city", i).remove("city_name").apply()
                cityChanged("Europe/Kiev")
            } else searchCity()
        }
    }
    private fun searchCity() {
        dlg.input(L("Город (любой страны)", "Місто (будь-якої країни)"), L("Например: Винница, Berlin, Тбилиси", "Наприклад: Вінниця, Berlin, Тбілісі"), "", L("Найти", "Знайти"), L("Отмена", "Скасувати")) { q ->
            if (q.isBlank()) return@input
            toast(L("Ищу…", "Шукаю…"))
            thread {
                val found = try {
                    val c = URL("https://geocoding-api.open-meteo.com/v1/search?count=10&format=json&language=$lang&name=" + java.net.URLEncoder.encode(q.trim(), "UTF-8")).openConnection() as HttpURLConnection
                    c.connectTimeout = 8000; c.readTimeout = 8000
                    val arr = JSONObject(c.inputStream.bufferedReader().readText()).optJSONArray("results")
                    (0 until (arr?.length() ?: 0)).map { arr!!.getJSONObject(it) }
                } catch (e: Exception) { null }
                ui.post {
                    when {
                        found == null -> toast(L("Нет связи с сервисом погоды", "Немає зв'язку з сервісом погоди"))
                        found.isEmpty() -> toast(L("Ничего не найдено", "Нічого не знайдено"))
                        else -> dlg.menu(L("Выбери город", "Обери місто"), found.map { j ->
                            listOf(j.optString("name"), j.optString("admin1"), j.optString("country")).filter { it.isNotBlank() }.distinct().joinToString(", ")
                        }) { k ->
                            val j = found[k]
                            prefs.edit().putString("city_name", j.optString("name")).putString("city_lat", j.getDouble("latitude").toString())
                                .putString("city_lon", j.getDouble("longitude").toString()).apply()
                            cityChanged(j.optString("timezone"))
                        }
                    }
                }
            }
        }
    }
    private fun cityChanged(tz: String) {
        refreshWeather()
        if (prefs.getBoolean("tz_auto", true) && tz.isNotBlank()) setTimeZone(tz)
        openSettingsAt("city")
    }

    /** System time zone through the TV's own adb (shell has SET_TIME_ZONE). [tz] comes from the network: only zone-name characters pass. */
    private fun setTimeZone(zone: String) {
        // newer zone names that this Android 11 tz database does not know yet
        val tz = if (zone in java.util.TimeZone.getAvailableIDs()) zone else mapOf("Europe/Kyiv" to "Europe/Kiev", "America/Ciudad_Juarez" to "America/Denver", "Pacific/Kanton" to "Pacific/Enderbury")[zone] ?: zone
        if (!Regex("[A-Za-z][A-Za-z0-9_+\\-/]{1,40}").matches(tz) || java.util.TimeZone.getTimeZone(tz).id != tz) return
        if (java.util.TimeZone.getDefault().id == tz) return
        thread {
            val ok = Shell.run(this, "service call alarm 3 s16 $tz") != null
            ui.post { toast(if (ok) L("Часовой пояс: ", "Часовий пояс: ") + tz else L("Не удалось сменить часовой пояс: нет доступа adb", "Не вдалося змінити часовий пояс: немає доступу adb")) }
        }
    }

    private val zones = listOf("Europe/Kiev", "Europe/Moscow", "Europe/Minsk", "Europe/Warsaw", "Europe/Berlin", "Europe/London", "Europe/Istanbul",
        "Asia/Tbilisi", "Asia/Dubai", "Asia/Almaty", "America/New_York", "America/Los_Angeles", "UTC")

    private fun speechLangName(c: String) = when (c) {
        "ru" -> L("русский", "російська"); "uk" -> L("украинский", "українська"); "en" -> L("английский", "англійська")
        else -> L("авто (русский, украинский, английский)", "авто (російська, українська, англійська)")
    }
    /** Voices of the TTS engines on the TV for answers; picking one says a test phrase with it. */
    private fun openVoices(again: Boolean = false) {
        AiSession.init(this)
        val v = AiSession.voices()
        // voices downloaded after the engine was bound are listed only after a rebind
        if (v.isEmpty() && !again) { AiSession.reloadTts(); ui.postDelayed({ openVoices(true) }, 2000); return }
        if (v.isEmpty()) { toast(L("Голосов нет. Поставь RHVoice и скачай в нём голоса", "Голосів немає. Встанови RHVoice і завантаж у ньому голоси")); return }
        val names = mapOf("ru" to L("русский", "російська"), "uk" to L("украинский", "українська"), "en" to L("английский", "англійська"))
        dlg.menu(L("Голос озвучки (OK: послушать и выбрать)", "Голос озвучення (OK: послухати й обрати)"), v.map { (c, n) ->
            (if (prefs.getString("tts_voice_$c", null) == n) "✓ " else "") + names[c] + " · " + n
        }, keepOpen = true) { k -> AiSession.sayTest(v[k].first, v[k].second); ui.postDelayed({ openVoices() }, 200) }
    }
    /** Clock: format, time zone (by the weather city or chosen), time from the network or set by hand. */
    private fun openClockMenu(focus: Int = 0) {
        val autoTime = android.provider.Settings.Global.getInt(contentResolver, android.provider.Settings.Global.AUTO_TIME, 1) == 1
        val tzAuto = prefs.getBoolean("tz_auto", true)
        val tz = java.util.TimeZone.getDefault().id
        val items = listOf(
            L("Формат: ", "Формат: ") + (if (prefs.getInt("clock", 0) == 0) L("24 часа", "24 години") else L("12 часов", "12 годин")),
            L("Часовой пояс: ", "Часовий пояс: ") + tz + "  " + (if (tzAuto) L("(по городу погоды)", "(за містом погоди)") else L("(вручную)", "(вручну)")),
            L("Время: ", "Час: ") + (if (autoTime) L("из интернета", "з інтернету") else L("вручную", "вручну")),
            L("Установить время вручную…", "Встановити час вручну…"),
            L("Установить дату вручную…", "Встановити дату вручну…"),
        )
        dlg.menu(L("Часы", "Годинник"), items, focus, keepOpen = true) { w ->
            when (w) {
                0 -> dlg.menu(L("Формат времени", "Формат часу"), listOf(L("24 часа", "24 години"), L("12 часов", "12 годин")).mapIndexed { i, t -> (if (i == prefs.getInt("clock", 0)) "✓  " else "     ") + t }, prefs.getInt("clock", 0)) { k -> prefs.edit().putInt("clock", k).apply(); ui.postDelayed({ openClockMenu(0) }, 250) }
                1 -> dlg.menu(L("Часовой пояс", "Часовий пояс"), listOf(L("По городу погоды", "За містом погоди")) + zones) { z ->
                    if (z == 0) {
                        prefs.edit().putBoolean("tz_auto", true).apply()
                        val n = prefs.getString("city_name", null)
                        if (n.isNullOrBlank()) setTimeZone("Europe/Kiev") else thread {
                            // the zone of a searched city is looked up again from its coordinates
                            try {
                                val c = URL("https://api.open-meteo.com/v1/forecast?latitude=${prefs.getString("city_lat", "0")}&longitude=${prefs.getString("city_lon", "0")}&timezone=auto").openConnection() as HttpURLConnection
                                c.connectTimeout = 8000; c.readTimeout = 8000
                                val t = JSONObject(c.inputStream.bufferedReader().readText()).optString("timezone")
                                ui.post { setTimeZone(t) }
                            } catch (e: Exception) { }
                        }
                    } else { prefs.edit().putBoolean("tz_auto", false).apply(); setTimeZone(zones[z - 1]) }
                    ui.postDelayed({ openClockMenu(1) }, 600)
                }
                2 -> {
                    android.provider.Settings.Global.putInt(contentResolver, android.provider.Settings.Global.AUTO_TIME, if (autoTime) 0 else 1)
                    openClockMenu(2)
                }
                3 -> dlg.input(L("Время (ЧЧ:ММ)", "Час (ГГ:ХХ)"), "21:30", SimpleDateFormat("HH:mm", Locale.US).format(Date()), "OK", L("Отмена", "Скасувати")) { s ->
                    val m = Regex("(\\d{1,2})[:.\\s](\\d{2})").find(s.trim())
                    if (m == null) { toast(L("Не понял время", "Не зрозумів час")); return@input }
                    val cal = java.util.Calendar.getInstance().apply {
                        set(java.util.Calendar.HOUR_OF_DAY, m.groupValues[1].toInt().coerceIn(0, 23)); set(java.util.Calendar.MINUTE, m.groupValues[2].toInt().coerceIn(0, 59)); set(java.util.Calendar.SECOND, 0)
                    }
                    setClock(cal.timeInMillis); ui.postDelayed({ openClockMenu(3) }, 600)
                }
                4 -> dlg.input(L("Дата (ДД.ММ.ГГГГ)", "Дата (ДД.ММ.РРРР)"), "15.12.2026", SimpleDateFormat("dd.MM.yyyy", Locale.US).format(Date()), "OK", L("Отмена", "Скасувати")) { s ->
                    val m = Regex("(\\d{1,2})[./\\-](\\d{1,2})[./\\-](\\d{4})").find(s.trim())
                    if (m == null) { toast(L("Не понял дату", "Не зрозумів дату")); return@input }
                    val cal = java.util.Calendar.getInstance().apply {
                        set(m.groupValues[3].toInt(), m.groupValues[2].toInt().coerceIn(1, 12) - 1, m.groupValues[1].toInt().coerceIn(1, 31))
                    }
                    setClock(cal.timeInMillis); ui.postDelayed({ openClockMenu(4) }, 600)
                }
            }
        }
    }
    /** Manual time: network time off, then the clock is set through the TV's own adb (shell has SET_TIME). */
    private fun setClock(ms: Long) {
        android.provider.Settings.Global.putInt(contentResolver, android.provider.Settings.Global.AUTO_TIME, 0)
        thread {
            val ok = Shell.run(this, "service call alarm 2 i64 $ms") != null
            ui.post { toast(if (ok) L("Часы установлены", "Годинник встановлено") else L("Не удалось: нет доступа adb", "Не вдалося: немає доступу adb")) }
        }
    }

    private fun keyboardName(): String {
        val cur = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: return "?"
        return try { (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).inputMethodList.first { it.id == cur }.loadLabel(packageManager).toString() } catch (e: Exception) { cur.substringBefore('/') }
    }
    /** Keyboard choice: Glass or any installed one. Over the TV's own debugging link it switches at once, otherwise via the system screens. */
    private fun openKeyboards() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        val all = imm.inputMethodList
        val cur = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
        val ci = all.indexOfFirst { it.id == cur }.coerceAtLeast(0)
        choose(L("Клавиатура", "Клавіатура"), all.map { it.loadLabel(packageManager).toString() + if (it.packageName == packageName) L("  (стеклянная)", "  (скляна)") else "" }, ci, 23) { k ->
            val id = all[k].id
            thread {
                val ok = Shell.run(this, "ime enable $id; ime set $id")?.contains("selected") == true
                if (!ok) ui.post {
                    toast(L("Включи «Glass» в списке клавиатур, потом выбери её", "Увімкни «Glass» у списку клавіатур, потім обери її"))
                    try { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) } catch (e: Exception) { }
                    ui.postDelayed({ imm.showInputMethodPicker() }, 400)
                }
            }
        }
    }

    /** Phone control: on/off, the pairing QR, the TV's name, a new key (cuts off all paired phones). */
    private fun openRemoteMenu(focus: Int = 0) {
        val on = Remote.enabled(this)
        val items = listOf(
            (if (on) "✓  " else "     ") + L("Включено", "Увімкнено"),
            L("Показать QR-код для телефона", "Показати QR-код для телефона"),
            L("Имя телевизора: ", "Назва телевізора: ") + Remote.tvName(this),
            L("Новый ключ (отключить все телефоны)", "Новий ключ (відключити всі телефони)"))
        dlg.menu(L("Управление с телефона", "Керування з телефона"), items, focus) { k ->
            when (k) {
                0 -> { prefs.edit().putBoolean("rc_on", !on).apply(); if (!on) Remote.start(this) else Remote.stop(); ui.postDelayed({ openRemoteMenu(0) }, 250) }
                1 -> { if (!on) { prefs.edit().putBoolean("rc_on", true).apply(); Remote.start(this) }; startActivity(Intent(this, RemotePairActivity::class.java)) }
                2 -> dlg.input(L("Имя телевизора", "Назва телевізора"), L("Гостиная", "Вітальня"), Remote.tvName(this), "OK", L("Отмена", "Скасувати")) { s ->
                    if (s.isNotBlank()) prefs.edit().putString("rc_name", s.trim().take(30)).apply(); ui.postDelayed({ openRemoteMenu(2) }, 250) }
                3 -> { Remote.newKey(this); toast(L("Новый ключ: подключи телефоны заново", "Новий ключ: підключи телефони заново")); ui.postDelayed({ openRemoteMenu(1) }, 250) }
            }
        }
    }

    /** A choice from a list (current one ticked); Back returns to the settings. */
    private fun choose(title: String, items: List<String>, cur: Int, back: Int, apply: (Int) -> Unit) {
        dlg.menu(title, items.mapIndexed { i, s -> (if (i == cur) "✓  " else "     ") + s }, cur.coerceIn(0, items.size - 1)) { k ->
            if (k != cur) apply(k)
            ui.postDelayed({ if (!isFinishing) openSettings(back) }, 250)
        }
    }

    /** Settings ids in the order shown: most needed first, rare and dangerous ones at the end. */
    private val settingsOrder = listOf("lang", "wall", "city", "clock", "phone", "key", "groq", "speech", "voice_on", "voice", "watch", "mic", "kbd",
        "net", "tvset", "android", "apps", "saver", "drift", "glass", "anim", "theme", "m3u", "upd", "upd_auto", "setup", "help", "tasks", "stock")
    private fun openSettingsAt(id: String) = openSettings(settingsOrder.indexOf(id).coerceAtLeast(0))

    private fun openSettings(focus: Int = 0) {
        val tick = "\u2713  "
        val label = mapOf(
            "lang" to L("Язык: Русский", "Мова: Українська") + L("  (лаунчер и система)", "  (лаунчер і система)"),
            "wall" to L("Фон: ", "Фон: ") + themeName(),
            "city" to L("Город погоды: ", "Місто погоди: ") + city().first,
            "clock" to L("Часы: ", "Годинник: ") + (if (prefs.getInt("clock", 0) == 0) L("24 часа", "24 години") else L("12 часов", "12 годин")) + " · " + java.util.TimeZone.getDefault().id,
            "phone" to L("Управление с телефона (Telegram): ", "Керування з телефона (Telegram): ") + (if (Remote.enabled(this)) L("вкл", "увімк") else L("выкл", "вимк")),
            "key" to L("ИИ: ключ Gemini API ", "ШІ: ключ Gemini API ") + (if (prefs.getString("gemini_key", "").isNullOrBlank()) L("(не задан)", "(не задано)") else L("(задан)", "(задано)")),
            "groq" to L("Распознавание речи: ", "Розпізнавання мовлення: ") + (if (prefs.getString("groq_key", "").isNullOrBlank()) L("Gemini (ключ Groq не задан)", "Gemini (ключ Groq не задано)") else "Whisper (Groq)"),
            "speech" to L("Язык речи: ", "Мова мовлення: ") + speechLangName(prefs.getString("speech_lang", "auto") ?: "auto"),
            "voice_on" to L("ИИ: озвучка ответов: ", "ШІ: озвучення відповідей: ") + listOf(L("выкл", "вимк"), L("голос телевизора (сразу)", "голос телевізора (одразу)"), L("голос Gemini (медленнее)", "голос Gemini (повільніше)"))[prefs.getInt("ai_voice", 1).coerceIn(0, 2)],
            "voice" to L("Голос озвучки ответов…", "Голос озвучення відповідей…"),
            "watch" to L("ИИ во время просмотра: ", "ШІ під час перегляду: ") + (if (prefs.getBoolean("ai_watch", true)) L("окно закрывается, ответ поверх видео", "вікно закривається, відповідь поверх відео") else L("окно остаётся открытым", "вікно лишається відкритим")),
            "mic" to L("Микрофон пульта в приложениях: ", "Мікрофон пульта в застосунках: ") + (if (micEverywhere()) L("ввод в поиск или ИИ", "введення в пошук або ШІ") else L("выкл", "вимк")),
            "kbd" to L("Клавиатура: ", "Клавіатура: ") + keyboardName(),
            "net" to L("Сеть: Wi-Fi или кабель", "Мережа: Wi-Fi або кабель"),
            "tvset" to L("Системные настройки телевизора", "Системні налаштування телевізора"),
            "help" to L("Удалённая помощь: ", "Віддалена допомога: ") + (if (Help.active(this)) L("включена до ", "увімкнена до ") + java.text.SimpleDateFormat("dd.MM HH:mm").format(java.util.Date(Help.until(this))) else L("выкл", "вимк")),
            "android" to L("Система Android: настройки, об устройстве, для разработчиков", "Система Android: налаштування, про пристрій, для розробників"),
            "apps" to L("Все приложения", "Усі застосунки"),
            "saver" to L("Заставка: ", "Заставка: ") + listOf(L("через 5 мин", "через 5 хв"), L("через 15 мин", "через 15 хв"), L("выключена", "вимкнена"))[prefs.getInt("saver", 0)],
            "drift" to L("Часы на заставке: ", "Годинник на заставці: ") + (if (prefs.getInt("drift", 0) == 0) L("летают, как DVD", "літають, як DVD") else L("по центру", "по центру")),
            "glass" to L("Стекло: ", "Скло: ") + listOf(L("оптическое (видеочип)", "оптичне (відеочип)"), L("упрощённое", "спрощене"), L("без размытия", "без розмиття"))[prefs.getInt("glass", 0).coerceIn(0, 2)],
            "anim" to L("Анимация запуска: ", "Анімація запуску: ") + (if (prefs.getInt("anim", 0) == 0) L("вкл", "увімк") else L("выкл", "вимк")),
            "theme" to L("Тема приложений: ", "Тема застосунків: ") + (if (prefs.getInt("sys_night", 0) == 1) L("тёмная", "темна") else L("светлая", "світла")),
            "m3u" to L("ТВ-каналы: свой плейлист ", "ТБ-канали: свій плейлист ") + (if (prefs.getString("ch_url", "").isNullOrBlank()) L("(не задан)", "(не задано)") else L("(задан)", "(задано)")),
            "upd" to L("Обновления: версия ", "Оновлення: версія ") + "1.${Updater.current(this)}" + L(" · проверить", " · перевірити"),
            "upd_auto" to L("Автообновление: ", "Автооновлення: ") + (if (prefs.getBoolean("upd_auto", true)) L("вкл (проверка раз в день)", "увімк (перевірка раз на день)") else L("выкл", "вимк")),
            "setup" to L("Установщик: программы, очистка, профиль ТВ", "Встановлювач: програми, очищення, профіль ТВ"),
            "tasks" to L("Диспетчер задач: нагрузка и процессы", "Диспетчер завдань: навантаження і процеси"),
            "stock" to L("Перейти на старый (заводской) лаунчер", "Перейти на старий (заводський) лаунчер"))
        dlg.menu(L("Настройки лаунчера", "Налаштування лаунчера"), settingsOrder.map { label[it] ?: it }, focus) { w ->
            when (settingsOrder[w]) {
                "net", "tvset", "android" -> backToSettings = w
                else -> Unit
            }
            when (settingsOrder[w]) {
                "lang" -> { val codes = listOf("ru", "uk", "en"); dlg.menu(L("Язык", "Мова"), listOf("Русский", "Українська", "English").mapIndexed { i, t -> (if (codes[i] == lang) tick else "     ") + t }, codes.indexOf(lang).coerceAtLeast(0)) { k -> if (codes[k] != lang) setLanguage(codes[k]) else ui.postDelayed({ openSettings(w) }, 250) } }
                "key" -> askKey()
                "city" -> openCityMenu()
                "wall" -> openWallpapers()
                "clock" -> openClockMenu()
                "saver" -> choose(L("Заставка", "Заставка"), listOf(L("через 5 мин", "через 5 хв"), L("через 15 мин", "через 15 хв"), L("выключена", "вимкнена")), prefs.getInt("saver", 0), w) { k -> prefs.edit().putInt("saver", k).apply(); resetIdle() }
                "drift" -> choose(L("Часы на заставке", "Годинник на заставці"), listOf(L("летают, как DVD", "літають, як DVD"), L("по центру", "по центру")), prefs.getInt("drift", 0), w) { k -> prefs.edit().putInt("drift", k).apply() }
                "glass" -> choose(L("Стекло", "Скло"), listOf(L("оптическое (видеочип)", "оптичне (відеочип)"), L("упрощённое", "спрощене"), L("без размытия", "без розмиття")), prefs.getInt("glass", 0).coerceIn(0, 2), w) { k -> prefs.edit().putInt("glass", k).apply(); applyGlassPref(); invalidateTiles() }
                "anim" -> choose(L("Анимация запуска", "Анімація запуску"), listOf(L("вкл", "увімк"), L("выкл", "вимк")), prefs.getInt("anim", 0), w) { k -> prefs.edit().putInt("anim", k).apply() }
                "apps" -> openAllApps()
                "net" -> openNetwork()
                "tvset" -> if (!startComp("com.cvte.settings", "com.cvte.settings.Settings")) openAny(listOf(Intent(android.provider.Settings.ACTION_SETTINGS)))
                "android" -> openAndroidMenu()
                "help" -> {
                    val on = Help.active(this)
                    val items = if (on) listOf(L("Выключить сейчас", "Вимкнути зараз")) else if (Help.hasKey(this)) listOf(L("Включить на 24 часа (тот же ключ)", "Увімкнути на 24 години (той самий ключ)")) else listOf(L("Нужен ключ: вставь флешку с GlassSetup/help.png", "Потрібен ключ: встав флешку з GlassSetup/help.png"))
                    val all = items + L("Взять ключ с флешки", "Взяти ключ з флешки")
                    dlg.menu(L("Удалённая помощь", "Віддалена допомога") + "\n" + java.text.SimpleDateFormat("dd.MM HH:mm").format(java.util.Date()) + "  " + L("ключ ", "ключ ") + Help.keyId(this) + "  " + Help.status() + "\n" + L("пульт: ", "пульт: ") + Remote.status(), all) { c ->
                        if (c == all.size - 1) {
                            // Android 6+: reading the stick needs the storage permission, asked here (it was never asked on boxes set up without the installer)
                            if (android.os.Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                                requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE), 77)
                            else Help.check(this)
                            ui.postDelayed({ Help.check(this) }, 6000)
                        } else
                        if (c == 0 && on) Help.off(this) else if (c == 0 && Help.hasKey(this)) Help.on(this) else Help.check(this)
                        ui.postDelayed({ openSettingsAt("help") }, 400)
                    }
                }
                "voice_on" -> choose(L("ИИ: озвучка ответов", "ШІ: озвучення відповідей"), listOf(L("выкл", "вимк"), L("голос телевизора (сразу)", "голос телевізора (одразу)"), L("голос Gemini (медленнее)", "голос Gemini (повільніше)")), prefs.getInt("ai_voice", 1).coerceIn(0, 2), w) { k -> prefs.edit().putInt("ai_voice", k).apply() }
                "mic" -> choose(L("Микрофон пульта в приложениях", "Мікрофон пульта в застосунках"), listOf(L("ввод в поиск или ИИ", "введення в пошук або ШІ"), L("выкл", "вимк")), if (micEverywhere()) 0 else 1, w) { k -> prefs.edit().putInt("mic_global", 1 - k).apply(); applyMicSetup() }
                "theme" -> dlg.menu(L("Тема приложений", "Тема застосунків"), listOf(L("светлая", "світла"), L("тёмная", "темна")).mapIndexed { i, t -> (if (i == prefs.getInt("sys_night", 0)) tick else "     ") + t }, prefs.getInt("sys_night", 0)) { k -> if (k != prefs.getInt("sys_night", 0)) setSystemTheme(k == 1) { openSettings(w) } else ui.postDelayed({ openSettings(w) }, 250) }
                "setup" -> { dlg.close(); startActivity(Intent(this, SetupActivity::class.java)) }
                "stock" -> dlg.menu(L("Перейти на старый лаунчер?", "Перейти на старий лаунчер?"), listOf(L("Да: Glass выключится полностью", "Так: Glass вимкнеться повністю"), L("Нет", "Ні"))) { c ->
                    if (c == 0) { toast(L("Вернуться: открой Glass в списке приложений старого лаунчера", "Повернутися: відкрий Glass у списку застосунків старого лаунчера")); LauncherMode.toStock(this) { toast(L("Старый лаунчер не найден", "Старий лаунчер не знайдено")) } } }
                "tasks" -> { dlg.close(); startActivity(Intent(this, TaskActivity::class.java)) }
                "speech" -> { val codes = listOf("auto", "ru", "uk", "en"); val cur = codes.indexOf(prefs.getString("speech_lang", "auto")).coerceAtLeast(0)
                    choose(L("Язык речи", "Мова мовлення"), codes.map { speechLangName(it) }, cur, w) { k -> prefs.edit().putString("speech_lang", codes[k]).apply() } }
                "voice" -> openVoices()
                "watch" -> choose(L("ИИ во время просмотра", "ШІ під час перегляду"), listOf(L("спросил — окно закрылось, видео идёт, ответ пузырём и голосом", "спитав — вікно закрилось, відео йде, відповідь бульбашкою і голосом"), L("окно остаётся открытым до ответа", "вікно лишається відкритим до відповіді")), if (prefs.getBoolean("ai_watch", true)) 0 else 1, w) { k -> prefs.edit().putBoolean("ai_watch", k == 0).apply() }
                "upd" -> checkUpdatesNow()
                "kbd" -> openKeyboards()
                "phone" -> openRemoteMenu()
                "upd_auto" -> choose(L("Автообновление", "Автооновлення"), listOf(L("вкл: раз в день проверять и предлагать новую версию", "увімк: раз на день перевіряти і пропонувати нову версію"), L("выкл: только вручную («Обновления»)", "вимк: лише вручну («Оновлення»)")), if (prefs.getBoolean("upd_auto", true)) 0 else 1, w) { k -> prefs.edit().putBoolean("upd_auto", k == 0).apply() }
                "groq" -> dlg.input(L("Ключ Groq (console.groq.com → API Keys)", "Ключ Groq (console.groq.com → API Keys)"), "gsk_…", prefs.getString("groq_key", "") ?: "", "OK", L("Отмена", "Скасувати"), uri = true) {
                    prefs.edit().putString("groq_key", it.trim()).apply(); ui.post { openSettings(w) }
                }
                "m3u" -> dlg.input(L("Свой плейлист M3U (ссылка)", "Свій плейлист M3U (посилання)"), "https://…/playlist.m3u", prefs.getString("ch_url", "") ?: "", "OK", L("Отмена", "Скасувати"), uri = true) {
                    prefs.edit().putString("ch_url", it.trim()).putLong("ch_t", 0).apply()
                    toast(if (it.isBlank()) L("Свой плейлист убран", "Свій плейлист прибрано") else L("Плейлист сохранён, каналы перепроверятся при открытии", "Плейлист збережено, канали перевіряться під час відкриття"))
                }
            }
        }
    }

    /** System dark/light mode: every app that follows the system theme switches (needs shell, see Shell). */
    private fun setSystemTheme(dark: Boolean, then: () -> Unit) {
        thread {
            val out = Shell.run(this, "cmd uimode night " + if (dark) "yes" else "no")
            ui.post {
                if (out == null) toast(L("Не удалось сменить тему: нет доступа adb", "Не вдалося змінити тему: немає доступу adb"))
                else { prefs.edit().putInt("sys_night", if (dark) 1 else 0).apply(); toast(if (dark) L("Тёмная тема в приложениях", "Темна тема в застосунках") else L("Светлая тема в приложениях", "Світла тема в застосунках")) }
                then()
            }
        }
    }

    // ---------- remote mic everywhere: our accessibility service + our speech recognizer ----------
    private var backToSettings = -1
    private val accessComp get() = "$packageName/${GlassAccess::class.java.name}"
    private fun micEverywhere(): Boolean {
        val on = Settings.Secure.getString(contentResolver, "enabled_accessibility_services") ?: ""
        return prefs.getInt("mic_global", 1) == 1 && (accessComp in on || "$packageName/.GlassAccess" in on)
    }
    /** Needs WRITE_SECURE_SETTINGS (granted once over adb). Re-applies itself after an update or a reset. */
    private fun applyMicSetup() {
        val want = prefs.getInt("mic_global", 1) == 1
        try {
            val cr = contentResolver
            val list = (Settings.Secure.getString(cr, "enabled_accessibility_services") ?: "").split(':').filter { it.isNotBlank() && !it.startsWith("$packageName/") }.toMutableList()
            if (want) list += accessComp
            Settings.Secure.putString(cr, "enabled_accessibility_services", list.joinToString(":"))
            Settings.Secure.putString(cr, "accessibility_enabled", if (list.isEmpty()) "0" else "1")
            val rec = "$packageName/${GlassRecognizer::class.java.name}"
            if (want) Settings.Secure.putString(cr, "voice_recognition_service", rec)
            else if (Settings.Secure.getString(cr, "voice_recognition_service") == rec) Settings.Secure.putString(cr, "voice_recognition_service", "")
        } catch (e: SecurityException) {
            android.util.Log.w("Glass", "mic setup: no WRITE_SECURE_SETTINGS", e)
        }
    }

    private fun askKey() {
        dlg.input(L("Ключ Gemini API (aistudio.google.com)", "Ключ Gemini API (aistudio.google.com)"), "AIza…", prefs.getString("gemini_key", "") ?: "", "OK", L("Отмена", "Скасувати"), uri = true) {
            prefs.edit().putString("gemini_key", it.trim()).remove("ai_model").remove("ai_chat_all").remove("ai_tts_all").remove("ai_model_t").apply(); toast(L("Ключ сохранён", "Ключ збережено"))
        }
    }

    /** Launcher strings + the TV's own system language (needs CHANGE_CONFIGURATION, granted over adb). */
    private fun setLanguage(l: String) {
        prefs.edit().putString("lang", l).apply()
        val loc = when (l) { "uk" -> Locale("uk", "UA"); "en" -> Locale("en", "US"); else -> Locale("ru", "RU") }
        try {
            val amClass = Class.forName("android.app.ActivityManager")
            val am = amClass.getMethod("getService").invoke(null)
            val cfg = am.javaClass.getMethod("getConfiguration").invoke(am) as android.content.res.Configuration
            cfg.setLocales(android.os.LocaleList(loc))
            try { cfg.javaClass.getField("userSetLocale").setBoolean(cfg, true) } catch (e: Exception) { }
            am.javaClass.getMethod("updatePersistentConfiguration", android.content.res.Configuration::class.java).invoke(am, cfg)
        } catch (e: Exception) {
            android.util.Log.w("Glass", "system locale", e)
            toast(L("Язык лаунчера сменён; системный не удалось", "Мову лаунчера змінено; системну не вдалося"))
        }
        recreate()
    }

    // ---------- live TV (free public streams, checked from this TV, own player) ----------
    private var chLoading = false
    private fun openChannels(force: Boolean = false) {
        val cached = if (force) null else (Channels.list.takeIf { it.isNotEmpty() } ?: Channels.cached(this))
        if (cached != null && cached.isNotEmpty()) { Channels.list = cached; showChannels(); return }
        // an older list is fine to show at once; the fresh check runs in the background and replaces it quietly
        val stale = if (force) null else Channels.cached(this, anyAge = true)?.takeIf { it.isNotEmpty() }
        if (stale != null) { Channels.list = stale; showChannels() }
        if (chLoading) { if (stale == null) toast(L("Каналы ещё проверяются…", "Канали ще перевіряються…")); return }
        chLoading = true
        val quiet = stale != null
        if (!quiet) toast(L("Проверяю каналы, это около минуты…", "Перевіряю канали, це близько хвилини…"))
        thread {
            var last = 0L
            val base = "https://iptv-org.github.io/iptv/"
            val src = mutableListOf(base + "countries/ua.m3u" to L("Украина", "Україна"), base + "countries/ru.m3u" to L("Россия", "Росія"),
                base + "languages/rus.m3u" to L("Другие на русском", "Інші російською"),
                "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8" to "Free-TV")
            prefs.getString("ch_url", "")?.trim()?.takeIf { it.startsWith("http") }?.let { src.add(0, it to L("Мой плейлист", "Мій плейлист")) }
            val res = Channels.refresh(this, src) { d, n ->
                val now = System.currentTimeMillis()
                if (!quiet && now - last > 4000) { last = now; ui.post { toast(L("Проверено каналов: $d из $n", "Перевірено каналів: $d з $n")) } }
            }
            ui.post {
                chLoading = false
                if (quiet) { if (res.isNotEmpty()) Channels.list = res }
                else { Channels.list = res; if (res.isEmpty()) toast(L("Рабочих каналов не найдено", "Робочих каналів не знайдено")) else showChannels() }
            }
        }
    }
    /** Channels by country / own playlist, then by genre; Up/Down in the player stays inside the picked group. */
    private fun showChannels() {
        val list = Channels.list
        val uk = lang == "uk"
        val groups = list.map { it.group }.distinct()
        val genres = list.flatMap { it.genres }.groupingBy { it }.eachCount().entries
            .sortedWith(compareBy<Map.Entry<String, Int>>({ if (it.key == "undefined") 1 else 0 }, { -it.value })).map { it.key }
        val fav = Channels.favList(this)
        val subsets = listOf(L("♥ Любимые каналы", "♥ Улюблені канали") to fav) +
            groups.map { g -> g to list.filter { it.group == g } } +
            genres.map { g -> (L("Жанр: ", "Жанр: ") + (if (lang == "en") g.replaceFirstChar { it.uppercase() } else Channels.genreName(g, uk))) to list.filter { g in it.genres } } +
            listOf(L("Все каналы", "Усі канали") to list)
        val search = L("Найти канал по названию", "Знайти канал за назвою")
        val items = listOf(subsets[0].let { (n, l) -> "$n  (${l.size})" }, search) + subsets.drop(1).map { (n, l) -> "$n  (${l.size})" } +
            L("Обновить и перепроверить список", "Оновити й перевірити список")
        fun names(sub: List<Channel>) = sub.map { (if (Channels.isFav(this, it)) "♥ " else "") + it.name }
        dlg.menu(L("ТВ-каналы · только рабочие", "ТБ-канали · лише робочі"), items) { gi ->
            when {
                gi == items.size - 1 -> ui.post { openChannels(true) }
                gi == 1 -> ui.post {
                    dlg.input(search, L("Например: дом кино, мир, ntv", "Наприклад: дом кино, мир, ntv"), "", L("Найти", "Знайти"), L("Отмена", "Скасувати")) { q ->
                        val n = Channels.norm(q)
                        val found = if (n.isEmpty()) emptyList() else list.filter { n in Channels.norm(it.name) }.distinctBy { it.url }
                        ui.post {
                            if (found.isEmpty()) toast(L("Не найдено среди рабочих каналов", "Не знайдено серед робочих каналів"))
                            else dlg.menu("${L("Найдено", "Знайдено")}: $q", names(found)) { w -> playChannel(found, w) }
                        }
                    }
                }
                else -> {
                    val (name, sub) = subsets[if (gi == 0) 0 else gi - 1]
                    ui.post {
                        if (sub.isEmpty()) toast(L("Пока пусто. В плеере нажми Меню, чтобы добавить канал в любимые", "Поки порожньо. У плеєрі натисни Меню, щоб додати канал в улюблені"))
                        else dlg.menu(name, names(sub)) { w -> playChannel(sub, w) }
                    }
                }
            }
        }
    }
    private fun playChannel(sub: List<Channel>, i: Int) {
        Channels.playing = sub
        startActivity(Intent(this, LiveTvActivity::class.java).putExtra("idx", i))
    }

    // ---------- assistant: an overlay activity, so the same one opens over any app ----------
    private fun openAi(listen: Boolean) {
        hideSaver(); dlg.close()
        startActivity(Intent(this, AssistActivity::class.java).putExtra("listen", listen).putExtra("fg", packageName))
        overridePendingTransition(0, 0)
    }
    /** While an overlay is up, nothing behind it may take focus (remote keys stay in the overlay). */
    private fun blockBehind(block: Boolean) {
        for (i in 0 until root.childCount) {
            val v = root.getChildAt(i)
            if (v === dlg || v === saver || v === toastTv) continue
            if (v is ViewGroup) v.descendantFocusability = if (block) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_AFTER_DESCENDANTS
            else if (v is Tile) v.isFocusable = !block   // the search bar sits directly in root: it must come back after a dialog
        }
    }

    private fun dnsStatus(): String {
        val mode = Settings.Global.getString(contentResolver, "private_dns_mode")
        val host = Settings.Global.getString(contentResolver, "private_dns_specifier")
        return if (mode == "hostname" && host != null) L("Фильтр рекламы включён: $host.", "Фільтр реклами увімкнено: $host.") else L("DNS-фильтр рекламы выключен.", "DNS-фільтр реклами вимкнено.")
    }

    private fun vpnActive(): Boolean {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        return try { cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true } } catch (e: Exception) { false }
    }
    private fun updateVpn() {
        val on = vpnActive()
        if (on == vpnOn) return
        vpnOn = on
        vpnDot.setColorFilter(if (on) 0xFF5BE37D.toInt() else 0x59FFFFFF, android.graphics.PorterDuff.Mode.SRC_IN)
        vpnDot.contentDescription = if (on) "VPN on" else "VPN off"
    }

    private fun netLabel(): String {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return L("Нет сети", "Немає мережі")
        val t = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> L("Кабель", "Кабель")
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> L("Сеть", "Мережа")
        }
        val dns = Settings.Global.getString(contentResolver, "private_dns_mode") == "hostname"
        return if (dns) "$t · " + L("без рекламы", "без реклами") else t
    }

    // ---------- weather ----------
    private fun refreshWeather() {
        val (name, lat, lon) = city()
        thread {
            try {
                val c = URL("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code&timezone=auto").openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                val j = JSONObject(c.inputStream.bufferedReader().readText()).getJSONObject("current")
                val t = j.getDouble("temperature_2m").roundToInt()
                val txt = (if (t > 0) "+$t" else "$t") + "°, " + wmo(j.getInt("weather_code"))
                ui.post { weather = txt; wxChip.title = if (name.length > 8) txt.substringBefore(",") + " · " + name.take(7) + "." else "$name $txt"; wxChip.requestLayout(); wxChip.invalidate() }
            } catch (e: Exception) { ui.post { wxChip.title = name; wxChip.requestLayout() } }
        }
        ui.removeCallbacks(weatherTick); ui.postDelayed(weatherTick, 30 * 60 * 1000L)
    }
    private val weatherTick = Runnable { refreshWeather() }
    private fun wmo(c: Int) = when (c) {
        0 -> L("ясно", "ясно"); 1, 2 -> L("малооблачно", "мінлива хмарність"); 3 -> L("облачно", "хмарно"); 45, 48 -> L("туман", "туман")
        in 51..57 -> L("морось", "мряка"); in 61..67, in 80..82 -> L("дождь", "дощ"); in 71..77, 85, 86 -> L("снег", "сніг"); in 95..99 -> L("гроза", "гроза"); else -> ""
    }

    // ---------- clock / idle / saver ----------
    private val clockTick = object : Runnable {
        override fun run() {
            val now = Date()
            val f = if (prefs.getInt("clock", 0) == 0) "HH:mm" else "h:mm a"
            timeTv.text = SimpleDateFormat(f, Locale.getDefault()).format(now)
            val ds = SimpleDateFormat("EEEE, d MMMM", Locale(lang)).format(now)
            dateTv.text = ds.replaceFirstChar { it.uppercase() }
            if (now.time / 1000 % 2 == 0L) updateVpn()
            saver.time = timeTv.text.toString(); saver.date = "${dateTv.text} · ${city().first} $weather"
            ui.postDelayed(this, 1000)
        }
    }
    private val idle = Runnable { if (hasWindowFocus()) showSaver() }
    // the box's or TV's own sleep / screensaver would otherwise come before ours: the screen stays on while Glass is
    // in front and someone used the remote in the last 4 hours, then the system may sleep as usual
    private val letSleep = Runnable { window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    private fun resetIdle() {
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ui.removeCallbacks(letSleep); ui.postDelayed(letSleep, 4 * 3600_000L)
        ui.removeCallbacks(idle)
        val m = listOf(5, 15, 0)[prefs.getInt("saver", 0)]
        if (m > 0) ui.postDelayed(idle, m * 60_000L)
    }
    private fun showSaver() { saver.bounce = prefs.getInt("drift", 0) == 0; saver.visibility = View.VISIBLE; saver.start() }
    private fun hideSaver() { saver.stop(); saver.visibility = View.GONE }

    // ---------- updates ----------
    /** A newer release: ask once; «Обновить» downloads it and opens the install window. */
    private var updPending: Updater.Rel? = null
    private var updOpen: Updater.Rel? = null
    private fun offerUpdate(r: Updater.Rel, manual: Boolean = false) {
        // shown once it is really on screen (Glass may be in the background); "seen" only after the user answered
        if (isFinishing || (!manual && !hasWindowFocus())) { updPending = r; return }
        updPending = null; updOpen = r
        dlg.menu(L("Новая версия Glass: ", "Нова версія Glass: ") + r.name, listOf(L("Обновить сейчас", "Оновити зараз"), L("Позже (есть в настройках: «Обновления»)", "Пізніше (є в налаштуваннях: «Оновлення»)"))) { k ->
            updOpen = null; prefs.edit().putInt("upd_seen", r.code).apply(); if (k == 0) runUpdate(r) }
    }
    private fun runUpdate(r: Updater.Rel) {
        prefs.edit().putLong("upd_self", System.currentTimeMillis()).apply()
        toast(L("Скачиваю обновление…", "Завантажую оновлення…"))
        var shown = 0
        thread {
            val err = Updater.install(applicationContext, r) { pc -> if (pc >= shown + 25) { shown = pc; ui.post { toast(L("Скачано ", "Завантажено ") + "$pc%") } } }
            ui.post { if (err != null) toast(L("Обновление не установлено: ", "Оновлення не встановлено: ") + err.take(80)) }
        }
    }
    private fun checkUpdatesNow() {
        toast(L("Проверяю обновления…", "Перевіряю оновлення…"))
        thread {
            val r = Updater.latest(); val cur = Updater.current(this)
            ui.post {
                when {
                    r == null -> toast(L("Не удалось проверить обновление: ", "Не вдалося перевірити оновлення: ") + (Updater.lastError ?: L("нет связи с GitHub", "немає зв'язку з GitHub")))
                    r.code <= cur -> toast(L("Установлена последняя версия", "Встановлено останню версію") + " (1.$cur)")
                    else -> offerUpdate(r, true)
                }
            }
        }
    }

    private fun toast(t: String) {
        toastTv.text = t
        toastTv.animate().cancel()
        toastTv.alpha = 0f; toastTv.translationY = d(24).toFloat()
        toastTv.animate().alpha(1f).translationY(0f).setDuration(220).withEndAction {
            toastTv.animate().alpha(0f).setStartDelay(3000).setDuration(300).start()
        }.start()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (!::prefs.isInitialized) return true   // still booting
        resetIdle()
        if (e.keyCode == KeyEvent.KEYCODE_VOICE_ASSIST) { if (e.action == KeyEvent.ACTION_UP) openAi(true); return true }
        if (dlg.isOpen) { if (dlg.onKey(e)) return true; return super.dispatchKeyEvent(e) }
        if (saver.visibility == View.VISIBLE) { if (e.action == KeyEvent.ACTION_UP) hideSaver(); return true }
        if (e.action == KeyEvent.ACTION_DOWN && e.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT && lostFocus()) { curRow = 0; animScroll(scroll, 0, false); toFav(); return true }
        if (e.action == KeyEvent.ACTION_DOWN && headerNav(e.keyCode)) return true
        if (e.action == KeyEvent.ACTION_DOWN) {
            when (e.keyCode) {
                KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_PROG_BLUE -> {
                    // Menu on an app tile: its actions (home screen / uninstall); elsewhere: launcher settings
                    val it = (currentFocus as? Tile)?.tag2 as? Item
                    val pkg = it?.let { i -> if (i.action == null) firstInstalled(i) else null }
                    if (pkg != null && e.keyCode == KeyEvent.KEYCODE_MENU) appMenu(pkg, it.title) else openSettings()
                    return true
                }
                KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_SEARCH -> { openSearch(); return true }
                KeyEvent.KEYCODE_PROG_YELLOW -> { cycleTheme(); return true }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> { toTop(); return true }
            }
            if (e.keyCode in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9) {
                val n = e.keyCode - KeyEvent.KEYCODE_1
                val favs = favDefs.filter { firstInstalled(it) != null }
                if (n < favs.size) { val f = favs[n]; if (f.action != null) f.action.invoke() else firstInstalled(f)?.let { launchPkg(it, null, f.tint, f.title) }; return true }
            }
        }
        return super.dispatchKeyEvent(e)
    }

    /**
     * Header row by hand (geometric focus search skipped the search bar):
     * favourites Up -> search bar; search bar Right -> chips, Down -> back to the favourite you came from.
     */
    private fun headerNav(k: Int): Boolean {
        val f = currentFocus as? Tile ?: return false
        when {
            f.kind == Tile.Kind.FAV && k == KeyEvent.KEYCODE_DPAD_UP -> { searchBar.requestFocus(); return true }
            f === searchBar -> when (k) {
                KeyEvent.KEYCODE_DPAD_DOWN -> { toFav(); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { wxChip.requestFocus(); return true }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> return true
            }
            f.kind == Tile.Kind.CHIP && f.parent === wxChip.parent -> when (k) {
                KeyEvent.KEYCODE_DPAD_DOWN -> { toFav(); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> if (f === wxChip) { searchBar.requestFocus(); return true }
                KeyEvent.KEYCODE_DPAD_UP -> return true
            }
        }
        return false
    }

    override fun onResume() {
        super.onResume()
        if (!::prefs.isInitialized) return
        launchView.visibility = View.GONE
        netChip.title = netLabel(); netChip.requestLayout()
        resetIdle()
        // the wallpaper was changed in the picker
        if (builtKey.isNotEmpty() && builtKey != Themes.key(prefs)) { rebuildBackdrop(); fillRows() }
        // the weather city was changed by the assistant
        val ck = prefs.getString("city_name", "") + prefs.getInt("city", 0)
        if (cityKey != null && cityKey != ck) refreshWeather()
        cityKey = ck
        if (prefs.getInt("mic_global", 1) == 1 && !micEverywhere()) applyMicSetup()
        updPending?.let { r -> ui.postDelayed({ offerUpdate(r) }, 1500) } ?: thread { Updater.checkDaily(applicationContext)?.let { r -> ui.postDelayed({ offerUpdate(r) }, 1500) } }
        Remote.start(this); Help.check(this)
        // after a force-stop Android marks our accessibility service "crashed" and does not bind it again by itself:
        // switch it off and on (we may write secure settings when that permission was granted)
        ui.postDelayed({ if (GlassAccess.inst == null && Installer.accessOn(this)) thread { try {
            val k = "enabled_accessibility_services"; val cur = Settings.Secure.getString(contentResolver, k) ?: return@thread
            Settings.Secure.putString(contentResolver, k, cur.split(':').filterNot { it.startsWith("$packageName/") }.joinToString(":"))
            Thread.sleep(800); Settings.Secure.putString(contentResolver, k, cur)
            android.util.Log.i("Glass", "accessibility service re-enabled")
        } catch (e: SecurityException) {
            // no right to switch it ourselves (no adb on this device): ask once per start, one button to the screen
            if (!askedAccess) { askedAccess = true; ui.post { if (hasWindowFocus()) dlg.menu(L("Система отключила службу Glass (пульт, ИИ, помощь). Включи её: Glass → Выключить → Включить",
                "Система вимкнула службу Glass (пульт, ШІ, допомога). Увімкни її: Glass → Вимкнути → Увімкнути"),
                listOf(L("Открыть спец. возможности", "Відкрити спец. можливості"), L("Не сейчас", "Не зараз"))) { k ->
                if (k == 0) try { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (x: Exception) { } } } }
        } catch (e: Exception) { } } }, 6000)
        thread { KeepOff.enforce(this) }
        // came back from a system screen opened from the launcher settings: back to those settings
        if (backToSettings >= 0) { val w = backToSettings; backToSettings = -1; ui.postDelayed({ openSettings(w) }, 150) }
    }

    private var askedAccess = false
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (!::prefs.isInitialized) return
        // Home pressed while already home: back to the start
        backToSettings = -1
        val upd = updOpen
        hideSaver(); dlg.close(); curRow = 0; animScroll(scroll, 0, false); firstFav?.requestFocus()
        if (upd != null) ui.postDelayed({ offerUpdate(upd) }, 700)   // the boot relaunch must not swallow the update offer
    }

    override fun onPause() { super.onPause(); ui.removeCallbacks(idle) }

    private fun pushScene() {
        val sc = Backdrop.sharp ?: return
        GlassGL.setScene(sc) { for (t in GlassGL.tiles) t.rebake() }
    }

    private fun applyGlassPref() {
        val g = prefs.getInt("glass", 0).coerceIn(0, 2)
        GlassGL.active = g == 0
        Backdrop.glassEnabled = g != 2
        for (t in GlassGL.tiles) { t.rebake(); t.invalidate() }
    }

    override fun onWindowFocusChanged(has: Boolean) {
        if (has) updPending?.let { r -> ui.postDelayed({ if (updPending === r) offerUpdate(r) }, 800) }
        super.onWindowFocusChanged(has)
        if (has && ::prefs.isInitialized) { window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY; fillRowsIfChanged() }
    }

    private var lastPkgCount = -1
    private fun fillRowsIfChanged() {
        val n = launchables().size
        if (lastPkgCount != -1 && n != lastPkgCount) fillRows()
        lastPkgCount = n
    }
}

/** Screensaver: big clock that drifts and bounces off the edges like the old DVD logo. */
class SaverView(ctx: Context, private val s: Float) : View(ctx) {
    var time = ""; var date = ""; var bounce = true
    private val colors = intArrayOf(0xFFF4F1EA.toInt(), 0xFF8FD3FF.toInt(), 0xFFFFB4A2.toInt(), 0xFFB8F2C8.toInt(), 0xFFFFE08A.toInt(), 0xFFD4B8FF.toInt())
    private var ci = 0
    private var x = -1f; private var y = -1f
    private var vx = 48f; private var vy = 34f
    private var last = 0L
    private var running = false
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.bold; textAlign = Paint.Align.CENTER }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    fun start() { running = true; x = -1f; last = 0L; vx = 48f * s * (if (Math.random() < .5) -1 else 1); vy = 34f * s * (if (Math.random() < .5) -1 else 1); invalidate() }
    fun stop() { running = false }
    override fun onDraw(c: Canvas) {
        c.drawColor(Color.BLACK)
        big.textSize = 200 * s; small.textSize = 30 * s
        val bw = big.measureText(time).coerceAtLeast(small.measureText(date)) / 2
        val bh = 120 * s
        if (x < 0) { x = width / 2f; y = height / 2f }
        val now = System.nanoTime()
        if (running && bounce && last != 0L) {
            val dt = ((now - last) / 1e9f).coerceAtMost(.1f)
            x += vx * dt; y += vy * dt
            val m = 40 * s; var hit = false
            if (x - bw < m) { x = m + bw; vx = -vx; hit = true } else if (x + bw > width - m) { x = width - m - bw; vx = -vx; hit = true }
            if (y - bh < m) { y = m + bh; vy = -vy; hit = true } else if (y + bh > height - m) { y = height - m - bh; vy = -vy; hit = true }
            if (hit) ci = (ci + 1) % colors.size
        }
        last = now
        big.color = colors[ci]; big.alpha = 220
        small.color = colors[ci]; small.alpha = 150
        c.drawText(time, x, y + 30 * s, big)
        c.drawText(date, x, y + 90 * s, small)
        // 25 fps is smooth enough for a slowly drifting clock and costs half of 60 (this TV has a weak GPU)
        if (running) postInvalidateDelayed(40)
    }
}

class BootReceiver : BroadcastReceiver() {
    // Запуск лаунчера після завантаження: одразу і ще двічі із затримкою,
    // бо штатна оболонка CVTE стартує трохи пізніше і перекриває нас
    override fun onReceive(ctx: Context, intent: Intent) {
        if (LauncherMode.isStock(ctx)) return   // the user chose the stock launcher: Glass stays off
        val app = ctx.applicationContext
        val pending = goAsync()
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        val open = Runnable {
            try { app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) } catch (e: Exception) { }
        }
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            // only an update started from Glass itself (the user was in Glass); an update in the background must not pull them out of a film
            val p = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE)
            if (System.currentTimeMillis() - p.getLong("upd_self", 0) > 15 * 60_000L) { pending.finish(); return }
            p.edit().remove("upd_self").apply()
            // after an update the CVTE firmware switches to the TV input ("Нет сигнала"): come back on screen
            h.postDelayed(open, 1500); h.postDelayed({ open.run(); pending.finish() }, 4000); return
        }
        h.post(open)
        h.postDelayed(open, 6000)
        h.postDelayed({ open.run(); pending.finish() }, 9000)
    }
}

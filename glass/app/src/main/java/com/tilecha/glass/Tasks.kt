package com.tilecha.glass

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * Task manager for the TV: CPU, memory, storage, temperature, and what runs, grouped by app.
 * Every row says what it is and whether it may be touched. Data comes from one `top` call over our own adb link
 * every 3 s, and only while the screen is open.
 */
object Procs {
    enum class Cat(val ru: String, val uk: String, val color: Int, val canStop: Boolean, val canDisable: Boolean, val noteRu: String, val noteUk: String) {
        CORE("Система", "Система", 0xFFE0645C.toInt(), false, false,
            "Ядро Android. Нельзя трогать: телевизор зависнет или перезагрузится.", "Ядро Android. Не можна чіпати: телевізор зависне або перезавантажиться."),
        TV("ТВ-служба", "ТВ-служба", 0xFFF0A04B.toInt(), false, false,
            "Служба телевизора: изображение, звук, пульт, тюнер. Не стоит трогать.", "Служба телевізора: зображення, звук, пульт, тюнер. Не варто чіпати."),
        SELF("Лаунчер", "Лаунчер", 0xFF6FB6FF.toInt(), false, false,
            "Этот лаунчер (Glass).", "Цей лаунчер (Glass)."),
        NEEDED("Нужно", "Потрібно", 0xFFE8D36A.toInt(), true, false,
            "Нужно для работы (клавиатура, голос, системные данные). Можно закрыть, само запустится, когда понадобится.", "Потрібно для роботи (клавіатура, голос, системні дані). Можна закрити, само запуститься, коли знадобиться."),
        APP("Приложение", "Застосунок", 0xFF7FD69A.toInt(), true, false,
            "Обычное приложение. Можно закрыть, это безопасно.", "Звичайний застосунок. Можна закрити, це безпечно."),
        OLD("Старый лаунчер", "Старий лаунчер", 0xFFA9B1BD.toInt(), true, false,
            "Заводской лаунчер. Пока работает Glass, он не нужен: можно закрыть.", "Заводський лаунчер. Поки працює Glass, він не потрібен: можна закрити."),
        JUNK("Лишнее", "Зайве", 0xFFC58CFF.toInt(), true, true,
            "Лишняя служба: можно закрыть или отключить совсем (вернуть можно в списке отключённых).", "Зайва служба: можна закрити або вимкнути зовсім (повернути можна у списку вимкнених).")
    }

    class Row(val key: String, var label: String, val pkg: String?, val cat: Cat) { var cpu = 0f; var mb = 0f; var count = 0 }
    class Snap(val cpu: Float, val cores: Int, val memTotal: Long, val memAvail: Long, val swapTotal: Long, val swapFree: Long, val temp: Float?, val rows: List<Row>)

    /** Services that keep the TV itself working (picture, sound, remote, tuner, adb). */
    private val TV_PKGS = setOf("com.cvte.tvservice", "com.cvte.tv.api.impl", "com.cvte.tv.globalui", "com.cvte.factory.service", "com.cvte.fac.menu",
        "com.cvte.tv.remotedebug", "com.cvte.tv.provision", "com.cvte.tv.tools", "com.cvte.tv.taskmanager", "com.cvte.tv.media")
    private val CORE_PKGS = setOf("android", "com.android.systemui", "com.android.phone", "com.android.permissioncontroller", "android.ext.services",
        "com.android.se", "com.android.keychain", "com.android.externalstorage", "com.android.bluetooth", "com.android.inputdevices", "com.android.shell",
        "com.android.networkstack", "com.android.networkstack.process", "com.android.location.fused", "com.android.packageinstaller", "com.android.vpndialogs")
    /** What the installer turns off on weak TVs; running ones are offered for disabling. */
    private val JUNK_PKGS = setOf("com.cvte.tv.pictorial", "com.stark.store", "com.cvte.tv.weather", "com.cvte.tv.systemupgrade", "com.cvte.tv.ucservice",
        "com.cvte.tv.steward", "com.seraphic.openinet.cvte", "com.google.android.youtube.tv", "com.google.android.gms", "com.android.vending",
        "com.google.android.gsf", "com.google.android.play.games", "com.maxhub.screenshare.server.tv", "com.screenshare.platform", "com.cvte.dssshare.dlna",
        "com.google.android.apps.wellbeing", "com.google.android.feedback", "com.android.printspooler", "com.android.wallpaperpicker",
        "com.android.providers.calendar", "com.google.android.syncadapters.contacts", "com.android.inputmethod.latin", "com.android.dreams.basic")

    private val pkgOf = HashMap<String, String?>()
    /** Process name -> its package ("com.google.android.gms.persistent" -> "com.google.android.gms"). */
    private fun pkgFor(ctx: Context, name: String): String? = pkgOf.getOrPut(name) {
        var n = name.substringBefore(':')
        while (n.contains('.')) {
            try { ctx.packageManager.getApplicationInfo(n, 0); return@getOrPut n } catch (e: Exception) { }
            n = n.substringBeforeLast('.')
        }
        null
    }

    private fun classify(ctx: Context, pkg: String): Cat {
        if (pkg == ctx.packageName) return Cat.SELF
        if (pkg in GlassAccess.stockLaunchers(ctx)) return Cat.OLD
        if (pkg in JUNK_PKGS) return Cat.JUNK
        if (pkg == "com.cvte.settings" || pkg == "com.android.tv.settings" || pkg == "com.android.settings") return Cat.APP   // settings screens: reopen on demand
        if (pkg in CORE_PKGS || pkg.startsWith("com.android.networkstack")) return Cat.CORE
        if (pkg in TV_PKGS || pkg.startsWith("com.mediatek.") || pkg.startsWith("com.mstar.") || pkg.startsWith("com.dczn.")) return Cat.TV
        val ime = Settings.Secure.getString(ctx.contentResolver, "default_input_method")?.substringBefore('/')
        val tts = Settings.Secure.getString(ctx.contentResolver, "tts_default_synth")
        if (pkg == ime || pkg == tts || pkg.startsWith("com.android.providers.") || pkg.startsWith("com.android.webview") || pkg == "com.google.android.webview") return Cat.NEEDED
        val ai = try { ctx.packageManager.getApplicationInfo(pkg, 0) } catch (e: Exception) { null }
        if (ai != null && ai.flags and ApplicationInfo.FLAG_SYSTEM != 0 && ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0) return Cat.NEEDED
        return Cat.APP
    }

    private val labels = HashMap<String, String>()
    fun label(ctx: Context, pkg: String): String = labels.getOrPut(pkg) {
        try { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(pkg, 0)).toString() } catch (e: Exception) { pkg }
    }

    private fun mb(s: String): Float {
        val t = s.trim(); if (t.isEmpty() || t == "0") return 0f
        val v = t.dropLast(1).toFloatOrNull() ?: return t.toFloatOrNull()?.let { it / 1024f } ?: 0f
        return when (t.last().uppercaseChar()) { 'G' -> v * 1024; 'M' -> v; 'K' -> v / 1024; else -> v / 1048576 }
    }

    /** Without the device's own adb (TV boxes): what an app may read itself. Memory from /proc/meminfo, CPU from /proc/stat
     *  (readable up to Android 7), apps from their running services (all of them up to Android 7) with their memory (PSS). */
    @Volatile var noAdb = false
    private fun cpuTicks(): LongArray? = try {
        val f = java.io.File("/proc/stat").readLines().first().trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
        longArrayOf(f.sum(), f.getOrElse(3) { 0 } + f.getOrElse(4) { 0 })
    } catch (e: Exception) { null }
    private fun sampleNoAdb(ctx: Context): Snap {
        noAdb = true
        val mem = HashMap<String, Long>()
        try { for (l in java.io.File("/proc/meminfo").readLines()) { val v = l.substringAfter(':').trim().substringBefore(' ').toLongOrNull(); if (v != null) mem[l.substringBefore(':').trim()] = v } } catch (e: Exception) { }
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        if (mem["MemTotal"] == null) { val mi = android.app.ActivityManager.MemoryInfo(); am.getMemoryInfo(mi); mem["MemTotal"] = mi.totalMem / 1024; mem["MemAvailable"] = mi.availMem / 1024 }
        val a = cpuTicks(); Thread.sleep(800); val b = cpuTicks()
        val cpu = if (a != null && b != null && b[0] > a[0]) ((1f - (b[1] - a[1]).toFloat() / (b[0] - a[0])) * 100f).coerceIn(0f, 100f) else 0f
        val temp = try { java.io.File("/sys/class/thermal/thermal_zone0/temp").readText().trim().toFloatOrNull()?.let { if (it > 1000) it / 1000f else it } } catch (e: Exception) { null }
        val rows = LinkedHashMap<String, Row>()
        val pids = HashMap<Int, String>()
        @Suppress("DEPRECATION") try { for (s in am.getRunningServices(300)) if (s.pid > 0) pids[s.pid] = s.service.packageName } catch (e: Exception) { }
        try { for (p in am.runningAppProcesses ?: emptyList()) p.pkgList?.firstOrNull()?.let { pids[p.pid] = it } } catch (e: Exception) { }
        val list = pids.entries.toList()
        val pss = try { am.getProcessMemoryInfo(list.map { it.key }.toIntArray()).map { it.totalPss / 1024f } } catch (e: Exception) { list.map { 0f } }
        val seen = HashSet<Int>()
        for ((i, e) in list.withIndex()) {
            val pkg = e.value
            val r = rows.getOrPut(pkg) { Row(pkg, label(ctx, pkg), pkg, classify(ctx, pkg)) }
            if (seen.add(e.key)) { r.mb += pss.getOrElse(i) { 0f }; r.count++ }
        }
        return Snap(cpu, Runtime.getRuntime().availableProcessors(), mem["MemTotal"] ?: 0, mem["MemAvailable"] ?: 0, mem["SwapTotal"] ?: 0, mem["SwapFree"] ?: 0, temp, rows.values.toList())
    }

    @Volatile private var triedRoot = false
    /** One sample (worker thread). */
    fun sample(ctx: Context): Snap? {
        val out = Shell.run(ctx, "grep -E '^(MemTotal|MemAvailable|SwapTotal|SwapFree):' /proc/meminfo; echo @@; " +
            "top -b -n 2 -d 1 -o USER,%CPU,RES,NAME; echo @@; cat /sys/class/thermal/thermal_zone0/temp 2>/dev/null") ?: return sampleNoAdb(ctx)
        val parts = out.split("@@")
        if (parts.size < 2) return null
        val mem = HashMap<String, Long>()
        for (l in parts[0].lines()) { val k = l.substringBefore(':').trim(); val v = l.substringAfter(':').trim().substringBefore(' ').toLongOrNull(); if (v != null) mem[k] = v }
        var cpu = 0f; var cores = 1
        val rows = LinkedHashMap<String, Row>()
        val kernel = Row("kernel", if (L(ctx) == "uk") "Ядро Linux і нативні служби" else "Ядро Linux и нативные службы", null, Cat.CORE)
        // two frames: the first has no CPU figures yet (nothing to compare with), use the second
        val frame = parts[1].substringAfterLast("Tasks:")
        for (l in frame.lines()) {
            val t = l.trim()
            val m = Regex("^(\\d+)%cpu.*?(\\d+)%idle").find(t)
            if (m != null) { val total = m.groupValues[1].toFloat(); cores = (total / 100).roundToInt().coerceAtLeast(1); cpu = ((total - m.groupValues[2].toFloat()) / total * 100f).coerceIn(0f, 100f); continue }
            if (t.startsWith("Mem:") || t.startsWith("Swap:") || t.contains(" total,")) continue
            val f = t.split(Regex("\\s+"), limit = 4)
            if (f.size < 4) continue
            val c = f[1].toFloatOrNull() ?: continue
            val name = f[3]; val res = mb(f[2])
            if (name == "top" || name == "sh" || name == "grep" || name == "cat") continue
            val pkg = if (name.contains('.') && !name.startsWith("[") && !name.startsWith("vendor.") && !name.startsWith("android.hardware") && !name.startsWith("mstar.") && !name.startsWith("mediatek.")) pkgFor(ctx, name) else null
            val r = when {
                name == "system_server" -> rows.getOrPut("system_server") { Row("system_server", "Android (system_server)", null, Cat.CORE) }
                name == "surfaceflinger" -> rows.getOrPut("surfaceflinger") { Row("surfaceflinger", if (L(ctx) == "uk") "Виведення зображення (surfaceflinger)" else "Вывод изображения (surfaceflinger)", null, Cat.CORE) }
                pkg != null -> rows.getOrPut(pkg) { Row(pkg, label(ctx, pkg), pkg, classify(ctx, pkg)) }
                else -> kernel
            }
            r.cpu += c / cores; r.mb += res; r.count++
        }
        rows["kernel"] = kernel
        var temp = parts.getOrNull(2)?.trim()?.toFloatOrNull()?.let { if (it > 1000) it / 1000f else it }
        // the shell user may not read the thermal sensor (SELinux); on userdebug firmware adbd can run as root, once per boot
        if (temp == null && !triedRoot) { triedRoot = true; if (Shell.root(ctx)) temp = Shell.run(ctx, "cat /sys/class/thermal/thermal_zone0/temp")?.trim()?.toFloatOrNull()?.let { if (it > 1000) it / 1000f else it } }
        return Snap(cpu, cores, mem["MemTotal"] ?: 0, mem["MemAvailable"] ?: 0, mem["SwapTotal"] ?: 0, mem["SwapFree"] ?: 0, temp, rows.values.toList())
    }
    private fun L(ctx: Context) = ctx.getSharedPreferences("glass", Context.MODE_PRIVATE).getString("lang", "ru")
}

class TaskActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private var S = 1f
    private fun d(v: Number) = (v.toFloat() * S).roundToInt()
    private val prefs by lazy { getSharedPreferences("glass", MODE_PRIVATE) }
    private val uk by lazy { prefs.getString("lang", "ru") == "uk" }
    private val en by lazy { prefs.getString("lang", "ru") == "en" }
    private fun L(ru: String, uk: String) = if (this.uk) uk else if (en) En.t(ru) else ru

    private val meters = ArrayList<Meter>()
    private lateinit var cpuCard: Meter; private lateinit var memCard: Meter; private lateinit var diskCard: Meter; private lateinit var tempCard: Meter
    private lateinit var listBox: LinearLayout
    private lateinit var listScroll: android.widget.ScrollView
    private lateinit var hint: TextView
    private lateinit var dlg: GlassDialog
    private lateinit var sortBtn: Tile
    private lateinit var offBtn: Tile
    private var rows: List<Procs.Row> = emptyList()
    private val rowViews = HashMap<String, RowView>()
    private var byCpu = false
    private var visible = false
    private var lastKey = 0L
    @Volatile private var busy = false

    /** Text of a stat card; the glass under it is a panel Tile whose glow takes the level colour. */
    inner class Meter(private val cap: String, val panel: FrameLayout) : View(this@TaskActivity) {
        var value = "–"; var sub = ""; var frac = 0f; var color = 0xFF7FD69A.toInt()
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        fun update() { GlassUi.panelTile(panel).let { if (it.tint != color) { it.tint = color; it.invalidate() } }; invalidate() }
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            p.setShadowLayer(d(6).toFloat(), 0f, d(1).toFloat(), 0x66000000)
            p.color = 0xB3FFFFFF.toInt(); p.textSize = d(24).toFloat(); p.typeface = Fonts.bold; c.drawText(cap.uppercase(), d(32).toFloat(), d(50).toFloat(), p)
            p.color = Color.WHITE; p.textSize = d(64).toFloat(); c.drawText(value, d(32).toFloat(), d(124).toFloat(), p)
            p.color = 0xCCFFFFFF.toInt(); p.textSize = d(22).toFloat(); p.typeface = Fonts.regular; c.drawText(sub, d(32).toFloat(), d(162).toFloat(), p)
            p.clearShadowLayer()
            val by = h - d(32); r.set(d(32).toFloat(), by, w - d(32), by + d(8))
            p.color = 0x33FFFFFF; c.drawRoundRect(r, d(4).toFloat(), d(4).toFloat(), p)
            r.right = r.left + (w - d(64)) * frac.coerceIn(0f, 1f); p.color = color; c.drawRoundRect(r, d(4).toFloat(), d(4).toFloat(), p)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        S = GlassUi.scale(this)
        val root = GlassUi.root(this)
        root.addView(GlassUi.text(this, S, 64, bold = true).apply { text = L("Диспетчер задач", "Диспетчер завдань") },
            FrameLayout.LayoutParams(-2, -2).apply { leftMargin = d(96); topMargin = d(64) })
        hint = GlassUi.text(this, S, 24, 0xCCFFFFFF.toInt()).apply {
            text = L("Обновляется каждые 3 секунды. OK на строке: что это и что с ним можно сделать.", "Оновлюється кожні 3 секунди. OK на рядку: що це і що з ним можна зробити.") }
        root.addView(hint, FrameLayout.LayoutParams(-2, -2).apply { leftMargin = d(96); topMargin = d(150) })

        val caps = listOf(L("Процессор", "Процесор"), L("Память", "Пам'ять"), L("Место", "Місце"), L("Температура", "Температура"))
        val cw = (1920 - 96 * 2 - 24 * 3) / 4
        caps.forEachIndexed { i, cap ->
            val panel = GlassUi.panel(this, S)
            val m = Meter(cap, panel); panel.addView(m, FrameLayout.LayoutParams(-1, -1)); meters += m
            root.addView(panel, FrameLayout.LayoutParams(d(cw), d(200)).apply { leftMargin = d(96 + i * (cw + 24)); topMargin = d(210) })
        }
        cpuCard = meters[0]; memCard = meters[1]; diskCard = meters[2]; tempCard = meters[3]

        val acts = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        sortBtn = GlassUi.chip(this, S, L("Сортировка: память", "Сортування: пам'ять")) {
            byCpu = !byCpu; sortBtn.title = if (byCpu) L("Сортировка: процессор", "Сортування: процесор") else L("Сортировка: память", "Сортування: пам'ять")
            sortBtn.requestLayout(); sortBtn.invalidate(); lastKey = 0; show(rows, force = true)
        }
        offBtn = GlassUi.chip(this, S, L("Отключённые", "Вимкнені"), R.drawable.ic_shield) { showDisabled() }
        acts.addView(sortBtn, LinearLayout.LayoutParams(-2, d(64)))
        acts.addView(GlassUi.chip(this, S, L("Освободить память", "Звільнити пам'ять"), R.drawable.ic_pulse) { freeMemory() }, LinearLayout.LayoutParams(-2, d(64)).apply { marginStart = d(20) })
        acts.addView(offBtn, LinearLayout.LayoutParams(-2, d(64)).apply { marginStart = d(20) })
        root.addView(acts, FrameLayout.LayoutParams(-2, -2).apply { leftMargin = d(96); topMargin = d(438) })

        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(d(4), d(10), d(4), d(30)) }
        listScroll = android.widget.ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipChildren = false; clipToPadding = false; isSmoothScrollingEnabled = true; addView(listBox) }
        root.addView(listScroll, FrameLayout.LayoutParams(d(1920 - 96 * 2 + 8), d(1080 - 530)).apply { leftMargin = d(92); topMargin = d(530) })
        // the focused row's text turns dark on the light bar, animated with the bar
        root.viewTreeObserver.addOnGlobalFocusChangeListener { a, b ->
            for (v in listOf(a, b)) (v?.parent as? FrameLayout)?.let { f -> (f.getChildAt(1) as? RowView)?.pulse() }
            if (b != null && b.parent?.parent === listBox) lastKey = System.currentTimeMillis()
        }

        dlg = GlassDialog(this, S)
        root.addView(dlg, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        sortBtn.requestFocus()
    }

    override fun onResume() { super.onResume(); visible = true; tick() }
    override fun onPause() { super.onPause(); visible = false; ui.removeCallbacksAndMessages(null) }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean { if (e.action == KeyEvent.ACTION_DOWN) lastKey = System.currentTimeMillis(); return super.dispatchKeyEvent(e) }
    override fun onBackPressed() { if (dlg.visibility == View.VISIBLE) dlg.close() else super.onBackPressed() }

    private fun tick() {
        if (!visible) return
        if (!busy && dlg.visibility != View.VISIBLE) {
            busy = true
            thread {
                val s = Procs.sample(applicationContext)
                ui.post { busy = false; if (s != null && visible) apply(s) else if (s == null) hint.text = L("Нет доступа к системе (adb). Нужна «Отладка по сети».", "Немає доступу до системи (adb). Потрібне «Налагодження по мережі».") }
            }
        }
        ui.postDelayed({ tick() }, 3000)
    }

    private fun mbText(mb: Float) = if (mb >= 1024) String.format("%.1f ГБ", mb / 1024) else "${mb.roundToInt()} МБ"
    private fun level(f: Float) = when { f < 0.6f -> 0xFF7FD69A.toInt(); f < 0.85f -> 0xFFF0C04B.toInt(); else -> 0xFFE0645C.toInt() }

    private fun apply(s: Procs.Snap) {
        cpuCard.value = "${s.cpu.roundToInt()}%"; cpuCard.sub = L("ядер: ${s.cores}", "ядер: ${s.cores}"); cpuCard.frac = s.cpu / 100f; cpuCard.color = level(cpuCard.frac); cpuCard.update()
        val used = (s.memTotal - s.memAvail) / 1024f; val tot = s.memTotal / 1024f
        memCard.value = "${(used / tot * 100).roundToInt()}%"
        memCard.sub = L("${mbText(used)} из ${mbText(tot)}", "${mbText(used)} з ${mbText(tot)}") + if (s.swapTotal > 0) " · swap ${mbText((s.swapTotal - s.swapFree) / 1024f)}" else ""
        memCard.frac = used / tot; memCard.color = level(memCard.frac); memCard.update()
        val st = android.os.StatFs("/data"); val dt = st.totalBytes / 1048576f; val df = st.availableBytes / 1048576f
        diskCard.value = mbText(df); diskCard.sub = L("свободно из ${mbText(dt)}", "вільно з ${mbText(dt)}"); diskCard.frac = 1 - df / dt; diskCard.color = level(diskCard.frac); diskCard.update()
        if (s.temp != null) { tempCard.value = "${s.temp.roundToInt()}°"; tempCard.sub = L("процессор", "процесор"); tempCard.frac = s.temp / 100f; tempCard.color = level((s.temp - 30) / 60f) }
        else { tempCard.value = "–"; tempCard.sub = L("датчик недоступен", "датчик недоступний") }
        tempCard.update()
        offBtn.title = L("Отключённые", "Вимкнені") + " (${KeepOff.list(this).size})"; offBtn.requestLayout(); offBtn.invalidate()
        show(s.rows)
    }

    /** New numbers every time; the order changes only when the remote has been idle a while, so rows do not jump under the cursor. */
    private fun show(fresh: List<Procs.Row>, force: Boolean = false) {
        val sorted = fresh.filter { it.mb >= 1f || it.cpu >= 0.5f }.sortedByDescending { if (byCpu) it.cpu * 1000 + it.mb / 1000 else it.mb }
        val reorder = force || rows.isEmpty() || System.currentTimeMillis() - lastKey > 6000
        rows = if (reorder) sorted else {
            val m = sorted.associateBy { it.key }
            rows.mapNotNull { m[it.key] } + sorted.filter { r -> rows.none { it.key == r.key } }
        }
        val focusedKey = rowViews.entries.firstOrNull { it.value.bar.isFocused }?.key
        val want = rows.map { r -> rowViews.getOrPut(r.key) { RowView() }.also { it.bind(r) } }
        val current = (0 until listBox.childCount).map { (listBox.getChildAt(it) as FrameLayout).getChildAt(1) }
        if (current != want) {
            listBox.removeAllViews()
            for (v in want) listBox.addView(v.frame, LinearLayout.LayoutParams(-1, d(84)).apply { bottomMargin = d(12) })
            focusedKey?.let { k -> rowViews[k]?.takeIf { it.frame.parent != null }?.bar?.requestFocus() }
        }
        rowViews.keys.retainAll(rows.map { it.key }.toSet())
    }

    /** A list row: a glass bar (focusable, like the home screen bars) with the process info drawn over it. */
    inner class RowView : View(this@TaskActivity) {
        var r: Procs.Row? = null
        val bar = Tile(this@TaskActivity, Tile.Kind.BAR, S).apply { isFocusable = true; isClickable = true; icon = null; setOnClickListener { r?.let { act(it) } } }
        val frame = FrameLayout(this@TaskActivity).apply { clipChildren = false; addView(bar, FrameLayout.LayoutParams(-1, -1)); addView(this@RowView, FrameLayout.LayoutParams(-1, -1)) }
        init { translationZ = 1000f; isFocusable = false }
        private var icon: Drawable? = null; private var iconPkg: String? = null
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val box = RectF()
        private var pulseUntil = 0L
        fun bind(row: Procs.Row) {
            r = row
            // the row is drawn by hand: say it to the assistant, remote help and screen readers
            bar.contentDescription = "${row.label} · ${L(row.cat.ru, row.cat.uk)} · ${mbText(row.mb)}"
            if (row.pkg != iconPkg) { iconPkg = row.pkg; icon = row.pkg?.let { try { packageManager.getApplicationIcon(it) } catch (e: Exception) { null } } }
            invalidate()
        }
        fun pulse() { pulseUntil = System.currentTimeMillis() + 400; invalidate() }
        private fun mix(a: Int, b: Int, k: Float): Int {
            fun ch(s: Int) = ((((a shr s) and 255) * (1 - k)) + (((b shr s) and 255) * k)).roundToInt() shl s
            return ch(24) or ch(16) or ch(8) or ch(0)
        }
        override fun onDraw(c: Canvas) {
            val row = r ?: return
            val k = bar.focusAmount
            // follow the bar when it grows on focus
            c.save(); c.scale(bar.scaleX, bar.scaleY, width / 2f, height / 2f); c.translate(bar.translationX, bar.translationY)
            val w = width.toFloat(); val h = height.toFloat()
            val fg = mix(Color.WHITE, 0xFF151A22.toInt(), k); val fg2 = mix(0xE6FFFFFF.toInt(), 0xFF303846.toInt(), k)
            var x = d(28).toFloat()
            val ic = icon
            if (ic != null) { val s = d(48); ic.setBounds(x.toInt(), ((h - s) / 2).toInt(), x.toInt() + s, ((h + s) / 2).toInt()); ic.draw(c) }
            else { p.color = row.cat.color; p.alpha = 170; c.drawCircle(x + d(24), h / 2, d(12).toFloat(), p); p.alpha = 255 }
            x += d(76)
            p.color = fg; p.textSize = d(28).toFloat(); p.typeface = Fonts.bold
            val nameMax = w * 0.40f
            var name = row.label; while (p.measureText(name) > nameMax && name.length > 4) name = name.dropLast(2)
            if (name != row.label) name = name.trimEnd() + "…"
            c.drawText(name, x, h / 2 + d(10), p)
            // category chip
            val chip = L(row.cat.ru, row.cat.uk)
            p.textSize = d(20).toFloat(); p.typeface = Fonts.bold
            val cx = w * 0.50f; val cw = p.measureText(chip) + d(28)
            box.set(cx, h / 2 - d(18), cx + cw, h / 2 + d(18))
            p.color = row.cat.color; p.alpha = (60 + 120 * k).toInt(); c.drawRoundRect(box, d(18).toFloat(), d(18).toFloat(), p)
            p.color = mix(row.cat.color, 0xFF151A22.toInt(), k); p.alpha = 255; c.drawText(chip, cx + d(14), h / 2 + d(7), p)
            // CPU and memory with a small bar
            p.typeface = Fonts.regular; p.textSize = d(26).toFloat(); p.color = fg2; p.textAlign = Paint.Align.RIGHT
            c.drawText(String.format("%.1f%%", row.cpu), w * 0.75f, h / 2 + d(9), p)
            c.drawText(mbText(row.mb), w - d(210), h / 2 + d(9), p)
            p.textAlign = Paint.Align.LEFT
            val bx = w - d(186); box.set(bx, h / 2 - d(4), w - d(32), h / 2 + d(4)); p.color = mix(0x33FFFFFF, 0x33000000, k); c.drawRoundRect(box, d(4).toFloat(), d(4).toFloat(), p)
            box.right = bx + (w - d(32) - bx) * (row.mb / 300f).coerceIn(0f, 1f); p.color = row.cat.color; c.drawRoundRect(box, d(4).toFloat(), d(4).toFloat(), p)
            c.restore()
            if (System.currentTimeMillis() < pulseUntil) postInvalidateOnAnimation()
        }
    }

    private fun act(r: Procs.Row) {
        val note = L(r.cat.noteRu, r.cat.noteUk)
        val items = mutableListOf<Pair<String, () -> Unit>>()
        if (r.cat.canStop && r.pkg != null) items += L("Закрыть (остановить)", "Закрити (зупинити)") to { stop(r) }
        if (r.cat.canDisable && r.pkg != null) items += L("Отключить совсем", "Вимкнути зовсім") to { disable(r) }
        items += L("Понятно", "Зрозуміло") to { }
        dlg.menu("${r.label}\n$note", items.map { it.first }) { i -> items[i].second() }
    }

    private fun done(msg: String) { hint.text = msg; lastKey = 0; tick() }

    private fun stop(r: Procs.Row) {
        if (r.cat == Procs.Cat.OLD) thread { LauncherMode.stopStock(this); ui.post { done(L("Старый лаунчер закрыт", "Старий лаунчер закрито")) } }
        else thread { kill(r.pkg); ui.post { done(L("Закрыто: ${r.label}", "Закрито: ${r.label}")) } }
    }

    /** force-stop over adb, else the background kill an app may do (the app's process ends if it is not on screen). */
    private fun kill(pkg: String?) {
        if (pkg == null) return
        if (Shell.run(this, "am force-stop $pkg") == null) try { (getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager).killBackgroundProcesses(pkg) } catch (e: Exception) { }
    }
    /** Without adb only the app's own system screen can turn it off or on: the user presses the button there. */
    private fun appScreen(pkg: String) = try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { }

    private fun disable(r: Procs.Row) {
        val pkg = r.pkg ?: return
        if (pkg in GlassAccess.stockLaunchers(this) || pkg == packageName) return   // never: the safety net and ourselves
        if (Procs.noAdb) { KeepOff.add(this, listOf(pkg)); appScreen(pkg); done(L("Нажми «Отключить» на экране программы", "Натисни «Вимкнути» на екрані програми")); return }
        thread {
            val ok = Shell.run(this, "pm disable-user --user 0 $pkg")?.contains("disabled") == true
            if (ok) KeepOff.add(this, listOf(pkg))
            ui.post { done(if (ok) L("Отключено: ${r.label}. Вернуть: кнопка «Отключённые».", "Вимкнено: ${r.label}. Повернути: кнопка «Вимкнені».") else L("Не удалось отключить", "Не вдалося вимкнути")) }
        }
    }

    /** Stops every ordinary app and junk service in the background (not the keyboard, voice or TV services). */
    private fun freeMemory() {
        val targets = rows.filter { it.pkg != null && (it.cat == Procs.Cat.APP || it.cat == Procs.Cat.JUNK || it.cat == Procs.Cat.OLD) }
        if (targets.isEmpty()) { done(L("Нечего закрывать", "Нічого закривати")); return }
        thread {
            for (t in targets) if (t.cat == Procs.Cat.OLD) LauncherMode.stopStock(this) else kill(t.pkg)
            ui.post { done(L("Закрыто приложений: ${targets.size} (примерно ${mbText(targets.sumOf { it.mb.toDouble() }.toFloat())})", "Закрито застосунків: ${targets.size} (приблизно ${mbText(targets.sumOf { it.mb.toDouble() }.toFloat())})")) }
        }
    }

    private fun showDisabled() {
        val offs = KeepOff.list(this).sortedBy { Procs.label(this, it).lowercase() }
        if (offs.isEmpty()) { dlg.menu(L("Отключённых нет", "Вимкнених немає"), listOf(L("Закрыть", "Закрити"))) { }; return }
        dlg.menu(L("Отключённые. OK: включить обратно", "Вимкнені. OK: увімкнути назад"), offs.map { Procs.label(this, it).let { l -> if (l == it) it else "$l  ($it)" } }) { i ->
            val pkg = offs[i]
            if (Procs.noAdb) { KeepOff.remove(this, listOf(pkg)); appScreen(pkg); done(L("Нажми «Включить» на экране программы", "Натисни «Увімкнути» на екрані програми")); return@menu }
            thread {
                Shell.run(this, "pm enable $pkg"); KeepOff.remove(this, listOf(pkg))
                ui.post { done(L("Включено обратно: ${Procs.label(this, pkg)}", "Увімкнено назад: ${Procs.label(this, pkg)}")) }
            }
        }
    }
}

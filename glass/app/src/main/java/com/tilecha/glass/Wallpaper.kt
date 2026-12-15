package com.tilecha.glass

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.*
import android.view.animation.PathInterpolator
import android.widget.*
import java.io.File
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** The wallpaper in use: one of THEMES (pref theme) or the user's own picture (pref wall_img). */
object Themes {
    val SCENES = listOf("Горы" to "Гори", "Море" to "Море", "Сияние" to "Сяйво", "Город" to "Місто", "Лес" to "Ліс", "Космос" to "Космос")

    fun current(p: SharedPreferences): Theme {
        val img = p.getString("wall_img", null)
        if (!img.isNullOrBlank() && File(img).canRead()) return custom(img, p.getInt("wall_acc", 0xFF8FB8FF.toInt()))
        return THEMES[p.getInt("theme", 0).coerceIn(0, THEMES.size - 1)]
    }
    fun custom(path: String, acc: Int) = Theme("Своя картинка", 0xFF0B0D12.toInt(), 0xFF0B0D12.toInt(), acc, Color.WHITE,
        0, 0, 0, acc, 0f, 0, path)
    /** What the current wallpaper is, to notice a change made elsewhere. */
    fun key(p: SharedPreferences) = "${p.getInt("theme", 0)}|${p.getString("wall_img", "")}"

    /** Pictures on the TV and on USB sticks: Download, Pictures, DCIM, and any stick (newest first). */
    fun images(): List<File> {
        val roots = ArrayList<File>()
        for (d in listOf("Download", "Pictures", "DCIM", "Wallpapers")) roots += File("/sdcard/$d")
        File("/storage").listFiles()?.filter { it.name != "emulated" && it.name != "self" }?.let { roots += it }
        val out = ArrayList<File>()
        fun walk(f: File, depth: Int) {
            val list = try { f.listFiles() } catch (e: Exception) { null } ?: return
            for (x in list) {
                if (x.isDirectory) { if (depth < 3 && !x.name.startsWith(".") && x.name != "Android") walk(x, depth + 1) }
                else if (x.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") && x.length() > 30_000) out += x
            }
        }
        for (r in roots) walk(r, 0)
        return out.distinctBy { it.canonicalPath }.sortedByDescending { it.lastModified() }.take(40)
    }

    /** The picture's average colour, a little brightened: the accent for glass tints over it. */
    fun accentOf(b: Bitmap): Int {
        val s = Bitmap.createScaledBitmap(b, 8, 8, true)
        var r = 0; var g = 0; var bl = 0
        for (y in 0 until 8) for (x in 0 until 8) { val c = s.getPixel(x, y); r += Color.red(c); g += Color.green(c); bl += Color.blue(c) }
        val hsv = FloatArray(3); Color.RGBToHSV(r / 64, g / 64, bl / 64, hsv)
        hsv[1] = (hsv[1] * 1.4f).coerceIn(.35f, 1f); hsv[2] = hsv[2].coerceIn(.75f, 1f)
        return Color.HSVToColor(hsv)
    }
}

/**
 * Wallpaper picker: every picture with all its colour schemes as small previews, plus the user's own pictures.
 * The focused one is shown full screen behind the list; OK puts it on the home screen.
 */
class WallpaperActivity : Activity() {
    private val ui = Handler(Looper.getMainLooper())
    private var S = 1f
    private fun d(v: Number) = (v.toFloat() * S).roundToInt()
    private val prefs by lazy { getSharedPreferences("glass", Context.MODE_PRIVATE) }
    private fun L(ru: String, uk: String) = when (prefs.getString("lang", "ru")) { "uk" -> uk; "en" -> En.t(ru); else -> ru }
    private lateinit var preview: ImageView
    private lateinit var previewOld: ImageView
    private lateinit var list: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var nameTv: TextView
    private val ease = PathInterpolator(0.2f, 0f, 0f, 1f)
    @Volatile private var alive = true
    private val thumbQueue = ArrayList<Pair<ImageView, () -> Bitmap?>>()

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        S = GlassUi.scale(this)
        val root = GlassUi.root(this)
        previewOld = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        preview = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        root.addView(previewOld, 2, FrameLayout.LayoutParams(-1, -1))
        root.addView(preview, 3, FrameLayout.LayoutParams(-1, -1))
        // shade under the list so the cards read well over any picture
        root.addView(View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xE6050608.toInt(), 0x99050608.toInt(), 0x00050608))
        }, FrameLayout.LayoutParams(-1, d(760), Gravity.BOTTOM))

        root.addView(GlassUi.text(this, S, 64, bold = true).apply { text = L("Обои", "Шпалери") }, FrameLayout.LayoutParams(-2, -2).apply { leftMargin = d(96); topMargin = d(70) })
        nameTv = GlassUi.text(this, S, 30, 0xE6FFFFFF.toInt()).apply { text = "" }
        root.addView(nameTv, FrameLayout.LayoutParams(-2, -2).apply { leftMargin = d(96); topMargin = d(160) })
        root.addView(GlassUi.text(this, S, 24, 0xB3FFFFFF.toInt()).apply { text = L("OK: поставить  ·  Назад: выйти", "OK: встановити  ·  Назад: вийти") },
            FrameLayout.LayoutParams(-2, -2).apply { leftMargin = d(96); topMargin = d(206) })

        scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; clipChildren = true; clipToPadding = true; isFocusable = false; isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(d(60)) }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(0, d(20), 0, d(120)) }
        scroll.addView(list)
        root.addView(scroll, FrameLayout.LayoutParams(-1, d(800), Gravity.BOTTOM))
        setContentView(root)

        var focusMe: View? = null
        for ((si, sn) in Themes.SCENES.withIndex()) {
            val idx = THEMES.indices.filter { THEMES[it].kind == si }
            val row = section(L(sn.first, sn.second))
            for (i in idx) {
                val t = THEMES[i]
                val isCur = prefs.getString("wall_img", "").isNullOrBlank() && prefs.getInt("theme", 0) == i
                val card = card(t.name.let { if (prefs.getString("lang", "ru") == "en") En.t(it) else it }, t.s2, isCur,
                    preview = { Backdrop.thumb(t, 640, 360) }) { pick(i, null, 0) }
                if (isCur) focusMe = card
                row.addView(card)
                queueThumb(card) { Backdrop.thumb(t, 320, 180) }
            }
        }
        // own pictures
        val own = section(L("Свои картинки", "Свої картинки"))
        val hint = GlassUi.text(this, S, 24, 0xCCFFFFFF.toInt()).apply { text = L("Ищу картинки…", "Шукаю картинки…") }
        own.addView(hint, LinearLayout.LayoutParams(-2, d(180)).apply { leftMargin = d(96) })
        hint.gravity = Gravity.CENTER_VERTICAL
        thread {
            // the launcher may read pictures once it has the storage permission (granted through the TV's own adb)
            if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                Shell.run(this, "pm grant $packageName android.permission.READ_EXTERNAL_STORAGE")
            val files = try { Themes.images() } catch (e: Exception) { emptyList() }
            ui.post {
                if (!alive) return@post
                if (files.isEmpty()) hint.text = L("Картинок нет. Скачай картинку (папка Download) или вставь флешку с картинками.", "Картинок немає. Завантаж картинку (тека Download) або встав флешку з картинками.")
                else {
                    own.removeView(hint)
                    val curImg = prefs.getString("wall_img", "")
                    for (f in files) {
                        val card = card(f.nameWithoutExtension.take(24), 0xFF1A1D24.toInt(), f.absolutePath == curImg,
                            preview = { decode(f, 640) }) { pick(-1, f, 0) }
                        own.addView(card)
                        if (f.absolutePath == curImg) focusMe = card
                        queueThumb(card) { decode(f, 320) }
                    }
                }
            }
        }
        (focusMe ?: list.getChildAt(1)?.let { (it as? HorizontalScrollView)?.getChildAt(0)?.let { r -> (r as ViewGroup).getChildAt(0) } })?.let { v -> ui.post { v.requestFocus() } }
        startThumbs()
    }

    override fun onDestroy() { alive = false; super.onDestroy() }

    private fun decode(f: File, w: Int): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        var ss = 1; while (o.outWidth / (ss * 2) >= w) ss *= 2
        val b = BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = ss }) ?: return null
        val h = w * 9 / 16
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val k = maxOf(w.toFloat() / b.width, h.toFloat() / b.height)
        Canvas(out).drawBitmap(b, null, RectF((w - b.width * k) / 2, (h - b.height * k) / 2, (w + b.width * k) / 2, (h + b.height * k) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
        b.recycle()
        return out
    }

    /** A titled row of cards. */
    private fun section(title: String): LinearLayout {
        list.addView(GlassUi.text(this, S, 30, bold = true).apply { text = title }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = d(96); topMargin = d(26); bottomMargin = d(14) })
        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; clipChildren = false; clipToPadding = false; isFocusable = false }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false; setPadding(d(96), d(10), d(96), d(10)) }
        hs.addView(row)
        list.addView(hs, LinearLayout.LayoutParams(-1, -2))
        return row
    }

    private fun card(name: String, placeholder: Int, current: Boolean, preview: () -> Bitmap?, onPick: () -> Unit): FrameLayout {
        val r = d(22).toFloat()
        val card = FrameLayout(this).apply {
            isFocusable = true; isClickable = true
            outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) { o.setRoundRect(0, 0, v.width, v.height, r) } }
            clipToOutline = true
            background = GradientDrawable().apply { cornerRadius = r; setColor(placeholder) }
            elevation = d(6).toFloat()
        }
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        card.addView(img, FrameLayout.LayoutParams(-1, -1))
        card.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xB3000000.toInt(), 0x00000000)) },
            FrameLayout.LayoutParams(-1, d(70), Gravity.BOTTOM))
        card.addView(GlassUi.text(this, S, 22, bold = true).apply { text = (if (current) "✓ " else "") + name; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
            FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { leftMargin = d(16); rightMargin = d(12); bottomMargin = d(12) })
        val ring = View(this).apply {
            background = GradientDrawable().apply { cornerRadius = r; setStroke(d(4), Color.WHITE) }; alpha = 0f
        }
        card.addView(ring, FrameLayout.LayoutParams(-1, -1))
        card.tag = img
        card.setOnFocusChangeListener { v, f ->
            v.animate().scaleX(if (f) 1.08f else 1f).scaleY(if (f) 1.08f else 1f).translationZ(if (f) d(12).toFloat() else 0f).setDuration(220).setInterpolator(ease).start()
            ring.animate().alpha(if (f) 1f else 0f).setDuration(200).start()
            if (f) { nameTv.text = name; showPreview(preview) }
        }
        card.setOnClickListener { onPick() }
        card.layoutParams = LinearLayout.LayoutParams(d(320), d(180)).apply { rightMargin = d(26) }
        return card
    }

    private var previewJob = 0
    /** The focused wallpaper full screen behind the list, after a short pause (fast scrolling does not render each one). */
    private fun showPreview(make: () -> Bitmap?) {
        val job = ++previewJob
        ui.postDelayed({
            if (job != previewJob || !alive) return@postDelayed
            thread {
                val b = try { make() } catch (e: Throwable) { null }
                ui.post {
                    if (job != previewJob || !alive || b == null) return@post
                    previewOld.setImageDrawable(preview.drawable); previewOld.alpha = preview.alpha
                    preview.setImageBitmap(b); preview.alpha = 0f
                    preview.animate().alpha(1f).setDuration(350).setInterpolator(ease).start()
                }
            }
        }, 260)
    }

    private fun queueThumb(card: View, make: () -> Bitmap?) { synchronized(thumbQueue) { thumbQueue += (card.tag as ImageView) to make } }
    /** Previews are drawn one after another in the background, the visible rows first (they were queued first). */
    private fun startThumbs() {
        thread {
            var idle = 0
            while (alive && idle < 40) {
                val job = synchronized(thumbQueue) { if (thumbQueue.isEmpty()) null else thumbQueue.removeAt(0) }
                if (job == null) { idle++; Thread.sleep(100); continue }
                idle = 0
                val b = try { job.second() } catch (e: Throwable) { null }
                if (b != null) ui.post { if (alive) { job.first.alpha = 0f; job.first.setImageBitmap(b); job.first.animate().alpha(1f).setDuration(250).start() } }
            }
        }
    }

    private fun pick(theme: Int, file: File?, unused: Int) {
        val e = prefs.edit()
        if (file != null) {
            val acc = decode(file, 160)?.let { Themes.accentOf(it) } ?: 0xFF8FB8FF.toInt()
            e.putString("wall_img", file.absolutePath).putInt("wall_acc", acc)
        } else e.putInt("theme", theme).remove("wall_img")
        e.apply()
        finish()
    }
}

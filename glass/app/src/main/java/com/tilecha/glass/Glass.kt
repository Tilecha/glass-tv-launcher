package com.tilecha.glass

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/** Colour palette of a background theme. */
data class Theme(
    val name: String, val s1: Int, val s2: Int, val s3: Int, val sun: Int,
    val m1: Int, val m2: Int, val m3: Int, val acc: Int, val stars: Float, val kind: Int = 0, val img: String? = null
)

val THEMES = listOf(
    Theme("Фьорд", 0xFF0B1F24.toInt(), 0xFF1E4D55.toInt(), 0xFF8DBDB5.toInt(), 0xFFEEF4F0.toInt(),
        0xFF1A3D43.toInt(), 0xFF102A2F.toInt(), 0xFF071A1D.toInt(), 0xFFFF6A4D.toInt(), .7f),
    Theme("Дюны", 0xFF3A1F1A.toInt(), 0xFFB4553A.toInt(), 0xFFF0B48A.toInt(), 0xFFFFF1D6.toInt(),
        0xFF8A3D2A.toInt(), 0xFF5E2A1F.toInt(), 0xFF2E1612.toInt(), 0xFFFFE0C2.toInt(), 0f),
    Theme("Лёд", 0xFF0F1C2E.toInt(), 0xFF3D6A94.toInt(), 0xFFCFE3F0.toInt(), 0xFFFFFFFF.toInt(),
        0xFF2C4F70.toInt(), 0xFF1B3550.toInt(), 0xFF0D1D30.toInt(), 0xFF8FD3FF.toInt(), .4f),
    Theme("Графит", 0xFF141518.toInt(), 0xFF2A2C31.toInt(), 0xFF4D5058.toInt(), 0xFFD9D9D9.toInt(),
        0xFF2B2D33.toInt(), 0xFF1F2125.toInt(), 0xFF111215.toInt(), 0xFFFF6A4D.toInt(), .3f),
    Theme("Море", 0xFF1B2140.toInt(), 0xFF7A4A78.toInt(), 0xFFF2A07A.toInt(), 0xFFFFE2B8.toInt(),
        0xFF2A3156.toInt(), 0xFF1A1F3A.toInt(), 0xFF0B0E1E.toInt(), 0xFFFF8A6B.toInt(), .2f, 1),
    Theme("Сияние", 0xFF040B16.toInt(), 0xFF0B2233.toInt(), 0xFF1C4A55.toInt(), 0xFFE8F6FF.toInt(),
        0xFF1A2E3A.toInt(), 0xFF0E1C25.toInt(), 0xFF070F15.toInt(), 0xFF4DFFB0.toInt(), .9f, 2),
    Theme("Город", 0xFF070A18.toInt(), 0xFF1A1840.toInt(), 0xFF4A2F6A.toInt(), 0xFFF4E9D8.toInt(),
        0xFF15152E.toInt(), 0xFF0D0D1F.toInt(), 0xFF080812.toInt(), 0xFFFFB45C.toInt(), .5f, 3),
    Theme("Лес", 0xFF1F2A2A.toInt(), 0xFF6F8A7A.toInt(), 0xFFE6D6B0.toInt(), 0xFFFFF0D0.toInt(),
        0xFF4E6A5C.toInt(), 0xFF2C4237.toInt(), 0xFF14231C.toInt(), 0xFFFFC27A.toInt(), 0f, 4),
    Theme("Космос", 0xFF05050C.toInt(), 0xFF0E0B22.toInt(), 0xFF1C1236.toInt(), 0xFFE9C9FF.toInt(),
        0xFFB07AE0.toInt(), 0xFF5A3A9A.toInt(), 0xFF1A1030.toInt(), 0xFFFF5FA2.toInt(), 1f, 5),
    // more colour schemes for every picture (indices above stay as they were: the pref stores the index)
    Theme("Рассвет", 0xFF2A2140.toInt(), 0xFFB06A8A.toInt(), 0xFFF6C6A6.toInt(), 0xFFFFF4E6.toInt(),
        0xFF6A4A72.toInt(), 0xFF452F52.toInt(), 0xFF1E1428.toInt(), 0xFFFF9FB8.toInt(), .2f, 0),
    Theme("Лазурь", 0xFF2B6CB0.toInt(), 0xFF6FB3E0.toInt(), 0xFFCFE8F5.toInt(), 0xFFFFFBEA.toInt(),
        0xFF2F7FB8.toInt(), 0xFF1E5E92.toInt(), 0xFF0E3A63.toInt(), 0xFF4FD1FF.toInt(), 0f, 1),
    Theme("Лунное море", 0xFF03060F.toInt(), 0xFF0D1B33.toInt(), 0xFF26406B.toInt(), 0xFFE8EEF8.toInt(),
        0xFF0F2240.toInt(), 0xFF0A1730.toInt(), 0xFF040A18.toInt(), 0xFF8FB8FF.toInt(), .9f, 1),
    Theme("Аметист", 0xFF07041A.toInt(), 0xFF150B33.toInt(), 0xFF2A1650.toInt(), 0xFFF0E6FF.toInt(),
        0xFF241A3A.toInt(), 0xFF160F28.toInt(), 0xFF0A0614.toInt(), 0xFFB36BFF.toInt(), .9f, 2),
    Theme("Фламинго", 0xFF0A0612.toInt(), 0xFF1E0F2A.toInt(), 0xFF3B1A3F.toInt(), 0xFFFFE6F2.toInt(),
        0xFF2A1E33.toInt(), 0xFF1A1222.toInt(), 0xFF0C0810.toInt(), 0xFFFF6FB5.toInt(), .9f, 2),
    Theme("Сумерки", 0xFF1B1F3A.toInt(), 0xFF5B4A7A.toInt(), 0xFFE0A27A.toInt(), 0xFFFFE7C2.toInt(),
        0xFF2C2848.toInt(), 0xFF1B1834.toInt(), 0xFF0F0D20.toInt(), 0xFFFFC46B.toInt(), .1f, 3),
    Theme("Неон", 0xFF05030C.toInt(), 0xFF13082A.toInt(), 0xFF2E0F4A.toInt(), 0xFFFF8FD8.toInt(),
        0xFF12122A.toInt(), 0xFF0A0A1C.toInt(), 0xFF05050F.toInt(), 0xFF3DF2FF.toInt(), .3f, 3),
    Theme("Туман", 0xFF1A2633.toInt(), 0xFF5C7A8F.toInt(), 0xFFC9D8E0.toInt(), 0xFFF4FAFF.toInt(),
        0xFF4C6475.toInt(), 0xFF2E4352.toInt(), 0xFF15222C.toInt(), 0xFF9FD6FF.toInt(), 0f, 4),
    Theme("Осень", 0xFF2A1A14.toInt(), 0xFF9A5A2E.toInt(), 0xFFF2C27A.toInt(), 0xFFFFF0C8.toInt(),
        0xFF8A4A24.toInt(), 0xFF5A2E18.toInt(), 0xFF2A140C.toInt(), 0xFFFF9A3D.toInt(), 0f, 4),
    Theme("Бирюза", 0xFF02080C.toInt(), 0xFF06202A.toInt(), 0xFF0C3A44.toInt(), 0xFFBFF8FF.toInt(),
        0xFF4FD8D0.toInt(), 0xFF1F7A86.toInt(), 0xFF0A2A33.toInt(), 0xFF3DF2C8.toInt(), 1f, 5),
    Theme("Марс", 0xFF0C0505.toInt(), 0xFF240C08.toInt(), 0xFF3D1610.toInt(), 0xFFFFD2A8.toInt(),
        0xFFE07A4A.toInt(), 0xFF9A3A22.toInt(), 0xFF3A140C.toInt(), 0xFFFF7A3D.toInt(), 1f, 5)
)

/**
 * Renders the landscape wallpaper once and keeps a tiny pre-blurred copy of it.
 * Glass tiles draw the matching piece of the blurred copy under themselves, which
 * looks like live backdrop blur but costs almost nothing on a weak TV chip.
 */
object Backdrop {
    var sharp: Bitmap? = null
    var scene: Bitmap? = null   // wallpaper without the text shading (GPU glass source)
    var blurred: Bitmap? = null
    var w = 1; var h = 1
    var glassEnabled = true
    /** Bumped on every rebuild: a tile baked over an older wallpaper sees a different key and bakes again. */
    var gen = 0
    private val filter = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)

    fun build(width: Int, height: Int, t: Theme) {
        w = width; h = height; gen++
        val s = width / 1920f
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(s, s)
        paint(c, t)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)


        // blurred copy: shrink a lot, then box-blur the tiny bitmap
        val sw = max(32, width / 8); val sh = max(18, height / 8)
        val small = Bitmap.createScaledBitmap(bmp, sw, sh, true).copy(Bitmap.Config.ARGB_8888, true)
        boxBlur(small, 3); boxBlur(small, 3); boxBlur(small, 3)

        val sceneCopy = bmp.copy(Bitmap.Config.ARGB_8888, false)
        // shading for text readability goes only on the sharp layer
        p.shader = LinearGradient(0f, 0f, 1920f * .68f, 0f, intArrayOf(0xA6050608.toInt(), 0x5A050608, 0x00050608), floatArrayOf(0f, .6f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, 1920f, 1080f, p)
        p.shader = LinearGradient(0f, 450f, 0f, 1080f, 0x00050608, 0xD9050608.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, 450f, 1920f, 1080f, p); p.shader = null

        sharp?.recycle(); blurred?.recycle()
        sharp = bmp; blurred = small; scene = sceneCopy
    }


    /** A small picture of a theme for the wallpaper picker (same drawing as the real wallpaper). */
    fun thumb(t: Theme, tw: Int, th: Int): Bitmap {
        val b = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.scale(tw / 1920f, th / 1080f); paint(c, t)
        return b
    }

    /** Own picture: centre-cropped to the screen, decoded no bigger than needed. */
    private fun drawImage(c: Canvas, path: String) {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        val target = (1920f * ((c.matrix.let { m -> val v = FloatArray(9); m.getValues(v); v[0] }))).toInt().coerceAtLeast(64)
        var ss = 1; while (o.outWidth / (ss * 2) >= target) ss *= 2
        val img = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = ss }) ?: return
        val k = maxOf(1920f / img.width, 1080f / img.height)
        val dw = img.width * k; val dh = img.height * k
        c.drawBitmap(img, null, RectF((1920f - dw) / 2, (1080f - dh) / 2, (1920f + dw) / 2, (1080f + dh) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
        img.recycle()
    }

    /** The wallpaper itself, drawn in 1920x1080 units. */
    private fun paint(c: Canvas, t: Theme) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (t.img != null) {
            p.color = t.s1; c.drawRect(0f, 0f, 1920f, 1080f, p)
            try { drawImage(c, t.img) } catch (e: Throwable) { android.util.Log.w("Glass", "wallpaper image", e) }
            return
        }
        // sky
        p.shader = LinearGradient(0f, 0f, 0f, 1080f, intArrayOf(t.s1, t.s2, t.s3), floatArrayOf(0f, .6f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, 1920f, 1080f, p); p.shader = null
        // stars
        val rnd = Random(7)
        p.color = Color.WHITE
        p.alpha = (255 * t.stars).toInt()
        if (t.stars > 0) repeat(90) { c.drawCircle(rnd.nextFloat() * 1920f, rnd.nextFloat() * 560f, 0.6f + rnd.nextFloat() * 1.8f, p) }
        p.alpha = 255
        // soft colour blobs (they make the glass look like glass)
        fun blob(x: Float, y: Float, r: Float, col: Int) {
            p.shader = RadialGradient(x, y, r, intArrayOf(withAlpha(col, 150), withAlpha(col, 0)), null, Shader.TileMode.CLAMP)
            c.drawCircle(x, y, r, p); p.shader = null
        }
        blob(170f, 750f, 550f, t.acc)
        blob(1200f, 880f, 500f, t.s3)
        blob(1600f, 190f, 450f, 0xFF6B8CFF.toInt())
        // mountains
        fun poly(col: Int, vararg pts: Float) {
            val path = Path(); path.moveTo(pts[0], pts[1])
            var i = 2
            while (i < pts.size) { path.lineTo(pts[i], pts[i + 1]); i += 2 }
            path.lineTo(1920f, 1080f); path.lineTo(0f, 1080f); path.close()
            p.color = col; c.drawPath(path, p)
        }
        fun pine(x: Float, base: Float, hgt: Float, col: Int) {
            p.color = col
            val wdt = hgt * .42f
            val path = Path()
            for (k in 0 until 3) {
                val top = base - hgt + k * hgt * .28f; val bot = base - hgt * .12f * (2 - k) - (if (k < 2) hgt * .1f else 0f)
                val ww = wdt * (.55f + k * .22f)
                path.moveTo(x, top); path.lineTo(x + ww / 2, bot); path.lineTo(x - ww / 2, bot); path.close()
            }
            path.addRect(x - hgt * .03f, base - hgt * .14f, x + hgt * .03f, base, Path.Direction.CW)
            c.drawPath(path, p)
        }
        fun hills(col: Int, y: Float, amp: Float, phase: Float, trees: Int, treeH: Float, treeCol: Int) {
            val path = Path(); path.moveTo(0f, 1080f)
            var x = 0f
            val ys = FloatArray(97)
            for (k in 0..96) { x = k * 20f; ys[k] = y + amp * (sin((x / 1920f * 5.2f + phase).toDouble()) * .6 + sin((x / 1920f * 11.3f + phase * 2).toDouble()) * .4).toFloat(); path.lineTo(x, ys[k]) }
            path.lineTo(1920f, 1080f); path.close()
            p.color = col; c.drawPath(path, p)
            if (trees > 0) { val r2 = Random((phase * 100).toInt()); repeat(trees) { val tx = r2.nextFloat() * 1920f; val k = (tx / 20f).toInt().coerceIn(0, 96); pine(tx, ys[k] + 6f, treeH * (.6f + r2.nextFloat() * .7f), treeCol) } }
        }
        when (t.kind) {
            1 -> { // sea at sunset: low sun, a glittering path on the water, islands on the horizon
                val hz = 660f
                p.shader = RadialGradient(1300f, hz - 40f, 520f, intArrayOf(withAlpha(t.sun, 150), withAlpha(t.sun, 0)), null, Shader.TileMode.CLAMP)
                c.drawCircle(1300f, hz - 40f, 520f, p); p.shader = null
                p.color = t.sun; c.drawCircle(1300f, hz - 30f, 110f, p)
                poly(t.m1, 0f, hz - 30f, 120f, hz - 60f, 260f, hz - 45f, 380f, hz - 10f, 420f, hz, 1920f, hz)
                poly(t.m1, 0f, hz, 1500f, hz, 1600f, hz - 22f, 1700f, hz - 34f, 1820f, hz - 12f, 1920f, hz - 8f)
                p.shader = LinearGradient(0f, hz, 0f, 1080f, intArrayOf(t.m1, t.m2, t.m3), null, Shader.TileMode.CLAMP)
                c.drawRect(0f, hz, 1920f, 1080f, p); p.shader = null
                val rr = Random(3)
                for (k in 0 until 70) {
                    val yy = hz + 6f + k * 6f; val spread = 60f + k * 7f
                    p.color = withAlpha(t.sun, (200 * (1f - k / 70f)).toInt().coerceAtLeast(10))
                    repeat(2) { val xx = 1300f + (rr.nextFloat() - .5f) * spread * 2; c.drawRect(xx - 18f - k * .6f, yy, xx + 18f + k * .6f, yy + 2.2f, p) }
                }
            }
            2 -> { // northern lights over a snowy pine forest
                // curtains: thin vertical strokes hanging from a wavy line, bright at the lower edge and fading upwards
                for ((i, col) in listOf(t.acc, 0xFF8F6BFF.toInt(), t.s3).withIndex()) {
                    var x = -10f
                    while (x < 1930f) {
                        val u = x / 1920f
                        val y = 330f + i * 60f + 80f * sin((u * 6.3f + i * 1.9f).toDouble()).toFloat() + 30f * sin((u * 17f + i).toDouble()).toFloat()
                        val hgt = 230f + 90f * sin((u * 9f + i * 2.3f).toDouble()).toFloat()
                        val a = (110 * (.55f + .45f * sin((u * 4f + i * 1.3f).toDouble()).toFloat())).toInt().coerceIn(20, 140)
                        p.shader = LinearGradient(0f, y - hgt, 0f, y + 16f, intArrayOf(withAlpha(col, 0), withAlpha(col, a / 2), withAlpha(col, a), withAlpha(col, 0)),
                            floatArrayOf(0f, .6f, .92f, 1f), Shader.TileMode.CLAMP)
                        c.drawRect(x, y - hgt, x + 5f, y + 16f, p)
                        x += 4f
                    }
                    p.shader = null
                }
                hills(t.m1, 720f, 40f, .3f, 40, 70f, t.m2)
                hills(t.m2, 830f, 30f, 1.7f, 34, 120f, t.m3)
                hills(t.m3, 960f, 22f, 2.9f, 18, 190f, 0xFF050A0E.toInt())
            }
            3 -> { // night city: skyline with lit windows, a moon, a river with reflections
                p.color = t.sun; p.alpha = 230; c.drawCircle(1500f, 250f, 80f, p); p.alpha = 255
                val rr = Random(11)
                fun skyline(col: Int, base: Float, minH: Float, maxH: Float, wMin: Float, wMax: Float, lit: Float) {
                    var x = -20f
                    while (x < 1940f) {
                        val bw = wMin + rr.nextFloat() * (wMax - wMin); val bh = minH + rr.nextFloat() * (maxH - minH)
                        p.color = col; c.drawRect(x, base - bh, x + bw, base, p)
                        if (rr.nextFloat() < .25f) c.drawRect(x + bw * .45f, base - bh - 40f, x + bw * .55f, base - bh, p)
                        var wy = base - bh + 14f
                        while (wy < base - 10f) {
                            var wx = x + 8f
                            while (wx < x + bw - 12f) { if (rr.nextFloat() < lit) { p.color = withAlpha(if (rr.nextBoolean()) t.acc else t.sun, 110 + rr.nextInt(120)); c.drawRect(wx, wy, wx + 6f, wy + 9f, p) }; wx += 14f }
                            wy += 20f
                        }
                        x += bw + 4f + rr.nextFloat() * 10f
                    }
                }
                skyline(t.m1, 800f, 160f, 420f, 60f, 140f, .12f)
                skyline(t.m2, 840f, 90f, 280f, 70f, 160f, .22f)
                p.shader = LinearGradient(0f, 840f, 0f, 1080f, intArrayOf(t.m3, 0xFF04060A.toInt()), null, Shader.TileMode.CLAMP)
                c.drawRect(0f, 840f, 1920f, 1080f, p); p.shader = null
                repeat(140) { p.color = withAlpha(if (rr.nextBoolean()) t.acc else t.sun, 30 + rr.nextInt(70)); val xx = rr.nextFloat() * 1920f; val yy = 850f + rr.nextFloat() * 200f; c.drawRect(xx, yy, xx + 10f + rr.nextFloat() * 30f, yy + 2f, p) }
            }
            4 -> { // misty forest hills at dawn
                p.shader = RadialGradient(1350f, 520f, 600f, intArrayOf(withAlpha(t.sun, 170), withAlpha(t.sun, 0)), null, Shader.TileMode.CLAMP)
                c.drawCircle(1350f, 520f, 600f, p); p.shader = null
                p.color = t.sun; p.alpha = 220; c.drawCircle(1350f, 520f, 90f, p); p.alpha = 255
                hills(t.m1, 600f, 60f, .9f, 60, 50f, t.m1)
                p.shader = LinearGradient(0f, 560f, 0f, 760f, intArrayOf(withAlpha(t.s3, 0), withAlpha(t.s3, 120), withAlpha(t.s3, 0)), null, Shader.TileMode.CLAMP)
                c.drawRect(0f, 560f, 1920f, 760f, p); p.shader = null
                hills(t.m2, 740f, 50f, 2.2f, 50, 90f, t.m2)
                hills(t.m3, 900f, 35f, 3.4f, 26, 180f, t.m3)
            }
            5 -> { // space: nebula, dense stars, a ringed planet
                val rr = Random(21)
                for ((x, y, col) in listOf(Triple(500f, 350f, t.acc), Triple(900f, 200f, t.s3), Triple(300f, 700f, 0xFF8F6BFF.toInt()))) {
                    p.shader = RadialGradient(x, y, 520f, intArrayOf(withAlpha(col, 110), withAlpha(col, 0)), null, Shader.TileMode.CLAMP)
                    c.drawCircle(x, y, 520f, p); p.shader = null
                }
                p.color = Color.WHITE
                repeat(260) { p.alpha = 60 + rr.nextInt(195); c.drawCircle(rr.nextFloat() * 1920f, rr.nextFloat() * 1080f, .5f + rr.nextFloat() * 1.6f, p) }
                p.alpha = 255
                val px = 1480f; val py = 760f; val pr = 300f
                c.save(); c.rotate(-18f, px, py)
                p.style = Paint.Style.STROKE; p.strokeWidth = 26f; p.color = withAlpha(t.sun, 120)
                c.drawArc(RectF(px - 560f, py - 120f, px + 560f, py + 120f), 180f, 180f, false, p)
                p.style = Paint.Style.FILL
                p.shader = RadialGradient(px - 120f, py - 140f, pr * 1.5f, intArrayOf(t.m1, t.m2, t.m3), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
                c.drawCircle(px, py, pr, p); p.shader = null
                p.style = Paint.Style.STROKE; p.strokeWidth = 26f; p.color = withAlpha(t.sun, 150)
                c.drawArc(RectF(px - 560f, py - 120f, px + 560f, py + 120f), 0f, 180f, false, p)
                p.style = Paint.Style.FILL
                c.restore()
            }
            else -> {
            // moon
            p.color = t.sun; p.alpha = 230
            c.drawCircle(1470f, 330f, 120f, p); p.alpha = 255
            poly(t.m1, 0f, 640f, 180f, 520f, 320f, 600f, 520f, 430f, 700f, 560f, 860f, 470f, 1040f, 590f, 1250f, 400f, 1420f, 540f, 1600f, 450f, 1780f, 560f, 1920f, 500f)
            poly(t.m2, 0f, 760f, 240f, 620f, 420f, 720f, 640f, 600f, 900f, 740f, 1120f, 640f, 1360f, 760f, 1560f, 650f, 1760f, 730f, 1920f, 680f)
            val near = Path().apply {
                moveTo(0f, 880f); cubicTo(300f, 800f, 520f, 840f, 760f, 860f)
                cubicTo(1000f, 880f, 1240f, 800f, 1500f, 830f); cubicTo(1700f, 850f, 1820f, 820f, 1920f, 830f)
                lineTo(1920f, 1080f); lineTo(0f, 1080f); close()
            }
            p.color = t.m3; c.drawPath(near, p)
            }
        }
    }

    private fun withAlpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)

    fun boxBlur(b: Bitmap, r: Int) {
        val w = b.width; val h = b.height
        if (w.toLong() * h > 16_000_000L) return
        val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        fun pass(src: IntArray, dst: IntArray, horizontal: Boolean) {
            val len = if (horizontal) w else h
            val lines = if (horizontal) h else w
            for (l in 0 until lines) {
                for (i in 0 until len) {
                    var rr = 0; var gg = 0; var bb = 0; var n = 0
                    for (k in -r..r) {
                        val j = (i + k).coerceIn(0, len - 1)
                        val idx = if (horizontal) l * w + j else j * w + l
                        val c = src[idx]
                        rr += (c shr 16) and 255; gg += (c shr 8) and 255; bb += c and 255; n++
                    }
                    val o = if (horizontal) l * w + i else i * w + l
                    dst[o] = (0xFF shl 24) or ((rr / n) shl 16) or ((gg / n) shl 8) or (bb / n)
                }
            }
        }
        pass(px, tmp, true); pass(tmp, px, false)
        b.setPixels(px, 0, w, 0, 0, w, h)
    }

    private val loc = IntArray(2)
    private val dst = Rect()

    /** Draws the blurred wallpaper aligned with where [v] currently is on screen. */
    private val fadePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 70 }
    private var sharpShader: BitmapShader? = null; private var sharpOf: Bitmap? = null
    private var blurShader: BitmapShader? = null; private var blurOf: Bitmap? = null
    private val shMatrix = android.graphics.Matrix()
    private val shPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    /** Fill a rounded rect with the wallpaper that is behind it on screen (no clipPath, no full-screen draws). */
    /** Only the blurred wallpaper under [v] (frosted rows in menus). */
    fun blurUnder(v: View, c: Canvas, r: RectF, rad: Float) {
        val bb = blurred ?: return
        if (blurOf !== bb) { blurShader = BitmapShader(bb, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP); blurOf = bb }
        v.getLocationOnScreen(loc)
        val sx = if (v.scaleX == 0f) 1f else v.scaleX
        val sy = if (v.scaleY == 0f) 1f else v.scaleY
        shMatrix.setScale(w.toFloat() / bb.width, h.toFloat() / bb.height)
        shMatrix.postTranslate(-loc[0].toFloat(), -loc[1].toFloat())
        shMatrix.postScale(1f / sx, 1f / sy)
        blurShader!!.setLocalMatrix(shMatrix)
        shPaint.shader = blurShader; shPaint.alpha = 255
        c.drawRoundRect(r, rad, rad, shPaint)
        shPaint.shader = null
    }
    fun fillUnder(v: View, c: Canvas, r: RectF, rad: Float) {
        val sb = sharp ?: return
        if (sharpOf !== sb) { sharpShader = BitmapShader(sb, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP); sharpOf = sb }
        v.getLocationOnScreen(loc)
        val sx = if (v.scaleX == 0f) 1f else v.scaleX
        val sy = if (v.scaleY == 0f) 1f else v.scaleY
        // bitmap -> screen (bitmap may be smaller/larger than the screen), then screen -> view
        shMatrix.setScale(w.toFloat() / sb.width, h.toFloat() / sb.height)
        shMatrix.postTranslate(-loc[0].toFloat(), -loc[1].toFloat())
        shMatrix.postScale(1f / sx, 1f / sy)
        sharpShader!!.setLocalMatrix(shMatrix)
        shPaint.shader = sharpShader; shPaint.alpha = 255
        c.drawRoundRect(r, rad, rad, shPaint)
        val bb = blurred
        if (bb != null) {
            if (blurOf !== bb) { blurShader = BitmapShader(bb, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP); blurOf = bb }
            shMatrix.setScale(w.toFloat() / bb.width, h.toFloat() / bb.height)
            shMatrix.postTranslate(-loc[0].toFloat(), -loc[1].toFloat())
            shMatrix.postScale(1f / sx, 1f / sy)
            blurShader!!.setLocalMatrix(shMatrix)
            shPaint.shader = blurShader; shPaint.alpha = 70
            c.drawRoundRect(r, rad, rad, shPaint)
        }
        shPaint.shader = null
    }
    /**
     * Refracted wallpaper while moving: the same lens displacement the GPU bake uses,
     * applied with a mesh (drawVertices + BitmapShader), so the edge bending follows the tile live.
     * texs are view-local coordinates of the backdrop point each vertex shows.
     */
    fun refractUnder(v: View, c: Canvas, verts: FloatArray, texs: FloatArray, idx: ShortArray) {
        val sb = sharp ?: return
        if (sharpOf !== sb) { sharpShader = BitmapShader(sb, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP); sharpOf = sb }
        v.getLocationOnScreen(loc)
        val sx = if (v.scaleX == 0f) 1f else v.scaleX
        val sy = if (v.scaleY == 0f) 1f else v.scaleY
        shMatrix.setScale(w.toFloat() / sb.width, h.toFloat() / sb.height)
        shMatrix.postTranslate(-loc[0].toFloat(), -loc[1].toFloat())
        shMatrix.postScale(1f / sx, 1f / sy)
        sharpShader!!.setLocalMatrix(shMatrix)
        shPaint.shader = sharpShader; shPaint.alpha = 255
        c.drawVertices(Canvas.VertexMode.TRIANGLES, verts.size, verts, 0, texs, 0, null, 0, idx, 0, idx.size, shPaint)
        val bb = blurred
        if (bb != null) {
            if (blurOf !== bb) { blurShader = BitmapShader(bb, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP); blurOf = bb }
            shMatrix.setScale(w.toFloat() / bb.width, h.toFloat() / bb.height)
            shMatrix.postTranslate(-loc[0].toFloat(), -loc[1].toFloat())
            shMatrix.postScale(1f / sx, 1f / sy)
            blurShader!!.setLocalMatrix(shMatrix)
            shPaint.shader = blurShader; shPaint.alpha = 80
            c.drawVertices(Canvas.VertexMode.TRIANGLES, verts.size, verts, 0, texs, 0, null, 0, idx, 0, idx.size, shPaint)
        }
        shPaint.shader = null
    }

    /** Clear glass while moving: the sharp wallpaper under the view, a touch of blur on top. */
    fun drawUnderClear(v: View, c: Canvas) {
        val sb = sharp ?: return
        v.getLocationOnScreen(loc)
        val sx = if (v.scaleX == 0f) 1f else v.scaleX
        val sy = if (v.scaleY == 0f) 1f else v.scaleY
        c.save()
        c.scale(1f / sx, 1f / sy)
        c.translate(-loc[0].toFloat(), -loc[1].toFloat())
        dst.set(0, 0, w, h)
        c.drawBitmap(sb, null, dst, filter)
        blurred?.let { c.drawBitmap(it, null, dst, fadePaint) }
        c.restore()
    }

    fun drawUnder(v: View, c: Canvas) {
        val b = blurred ?: return
        v.getLocationOnScreen(loc)
        val sx = if (v.scaleX == 0f) 1f else v.scaleX
        val sy = if (v.scaleY == 0f) 1f else v.scaleY
        c.save()
        c.scale(1f / sx, 1f / sy)
        c.translate(-loc[0].toFloat(), -loc[1].toFloat())
        dst.set(0, 0, w, h)
        c.drawBitmap(b, null, dst, filter)
        c.restore()
    }
}

/** One glass tile. Draws everything itself to keep the view tree tiny. */
/**
 * The backdrop-independent part of the baked glass (fresnel rim, edge line, gloss, app-colour light),
 * computed once per tile shape with the exact shader formulas, drawn additively while the tile moves.
 */
object GlassLight {
    // white light per shape+focus, and a tint-free glow mask per shape+glow type: few entries, no thrash
    private val cache = HashMap<String, Bitmap>()
    private fun put(k: String, b: Bitmap): Bitmap { if (cache.size > 80) cache.clear(); cache[k] = b; return b }
    private val empty: Bitmap by lazy { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }
    private fun sdfOf(w: Int, h: Int, rad: Float): (Float, Float) -> Float {
        val cx = w / 2f; val cy = h / 2f; val bx = w / 2f - rad; val by = h / 2f - rad
        return { x, y ->
            val qx = kotlin.math.abs(x - cx) - bx; val qy = kotlin.math.abs(y - cy) - by
            val ox = maxOf(qx, 0f); val oy = maxOf(qy, 0f)
            kotlin.math.sqrt(ox * ox + oy * oy) + minOf(maxOf(qx, qy), 0f) - rad
        }
    }
    /** Rim, edge line, gloss: premultiplied grey light to be ADDed. */
    fun light(w: Int, h: Int, rad: Float, s: Float, focus: Float): Bitmap {
        val key = "L$w,$h,$rad,$s,$focus"
        cache[key]?.let { return it }
        if (w <= 0 || h <= 0 || w > 4096 || h > 4096) return empty   // a view measured absurdly large (seen on a TV box: 1.4 billion px) must not crash the launcher
        val px = IntArray(w * h); val sdf = sdfOf(w, h, rad)
        val bevel = 20f * s + rad * 0.4f
        val lx = -0.7f / 1.2207f; val ly = -1f / 1.2207f
        val lineW = 1.5f * s + 0.8f * focus + 0.6f
        for (y in 0 until h) for (x in 0 until w) {
            val p0 = x + 0.5f; val p1 = y + 0.5f
            val d = sdf(p0, p1)
            if (d > 0.5f) continue
            val aa = (0.5f - d).coerceIn(0f, 1f)
            var nx = sdf(p0 + 1, p1) - sdf(p0 - 1, p1); var ny = sdf(p0, p1 + 1) - sdf(p0, p1 - 1)
            val nl = kotlin.math.sqrt(nx * nx + ny * ny).coerceAtLeast(1e-5f); nx /= nl; ny /= nl
            val u = 1f - (-d / bevel).coerceIn(0f, 1f); val rim = u * u * u * u * u
            val lit = maxOf(nx * lx + ny * ly, 0f)
            var v = rim * (0.18f + 0.60f * lit) * (0.8f + 0.6f * focus)
            val e = ((-d) / lineW).coerceIn(0f, 1f)
            v += (0.40f + 0.45f * focus) * (1f - e * e * (3 - 2 * e)) * (0.35f + 0.65f * lit)
            val gy = (p1 / (h * 0.55f)).coerceIn(0f, 1f)
            v += 0.05f * (1 - gy) * (1 - gy) + 0.012f + 0.04f * focus
            val c = (v.coerceIn(0f, 1f) * aa * 255).toInt()
            // grey: premultiplied (c,c,c,c) == unpremultiplied (255,255,255,c)
            px[y * w + x] = (c shl 24) or 0xFFFFFF
        }
        return put(key, Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888))
    }
    /** App-colour glow falloff q^2 inside the shape, as alpha; tinted at draw time. */
    fun glow(w: Int, h: Int, rad: Float, type: Int): Bitmap {
        val key = "G$w,$h,$rad,$type"
        cache[key]?.let { return it }
        if (w <= 0 || h <= 0 || w > 4096 || h > 4096) return empty   // a view measured absurdly large (seen on a TV box: 1.4 billion px) must not crash the launcher
        val px = IntArray(w * h); val sdf = sdfOf(w, h, rad)
        val ox = if (type == 0) w.toFloat() else 0f; val oy = if (type == 0) 0f else h / 2f
        val rr = if (type == 0) w * 1.15f else w * 0.75f
        for (y in 0 until h) for (x in 0 until w) {
            val p0 = x + 0.5f; val p1 = y + 0.5f
            val d = sdf(p0, p1); if (d > 0.5f) continue
            val aa = (0.5f - d).coerceIn(0f, 1f)
            val dx = p0 - ox; val dy = p1 - oy
            val q = 1f - (kotlin.math.sqrt(dx * dx + dy * dy) / rr).coerceIn(0f, 1f)
            px[y * w + x] = ((q * q * aa * 255).toInt() shl 24) or 0xFFFFFF
        }
        return put(key, Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888))
    }
}

class Tile(ctx: Context, val kind: Kind, private val s: Float) : View(ctx) {
    enum class Kind { FAV, SMALL, WIDE, CHIP, BAR }
    companion object { val EASE = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f) }

    var title = ""
    var sub = ""
    var icon: Drawable? = null
    var iconIsGlyph = true
    var tint = 0xFF6B8CFF.toInt()
    var tint2 = Color.WHITE
    var hotkey = ""

    // the text is drawn, not a TextView: tell accessibility (the assistant, remote help, screen readers) what the tile says
    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (contentDescription.isNullOrEmpty()) info.contentDescription = listOf(title, sub).filter { it.isNotBlank() }.joinToString(". ")
        info.className = android.widget.Button::class.java.name
    }
    var badge = ""
    var onFocus: ((Tile) -> Unit)? = null
    var tag2: Any? = null

    private val shape = Path()
    private val rect = RectF()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val tp = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private var sheen = -1f
    private var sheenAnim: ValueAnimator? = null

    init {
        isFocusable = true
        isClickable = true
        setWillNotDraw(false)
    }

    private val radius get() = when (kind) {
        Kind.FAV -> 30f * s; Kind.CHIP, Kind.BAR -> height / 2f; else -> 26f * s
    }

    // ---- GPU-baked optical glass ----
    var focusAmount = 0f; private set
    private var focusAnim: ValueAnimator? = null
    private val chipLike get() = kind == Kind.CHIP || kind == Kind.BAR
    private val gpu get() = GlassGL.active && rootView === GlassGL.ownerRoot
    private var baked0: Bitmap? = null
    private var baked1: Bitmap? = null
    private var bakedKey = ""
    private var bake1Key = ""
    private val loc2 = IntArray(2)
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val rebakeRun = Runnable { doBake() }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); GlassGL.tiles += this; rebake() }
    override fun onDetachedFromWindow() { GlassGL.tiles -= this; removeCallbacks(rebakeRun); super.onDetachedFromWindow() }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); rebake() }

    /** Screen position without this view's own scale/translation animation. */
    private fun restKey(): String {
        val p = parent as? View ?: return ""
        p.getLocationOnScreen(loc2)
        return "${loc2[0] + left},${loc2[1] + top},$width,$height,${Backdrop.gen}"
    }

    fun rebake() { if (GlassGL.active) { removeCallbacks(rebakeRun); postDelayed(rebakeRun, 150) } }
    private val visTmp = Rect()
    // lens mesh for the moving state (same maths as the GPU shader)
    private var meshW = 0f; private var meshH = 0f
    private var mVerts = FloatArray(0); private var mOff0 = FloatArray(0); private var mOff1 = FloatArray(0)
    private var mTex = FloatArray(0); private var mIdx = ShortArray(0)
    private val clipP = Path()
    private var glowFilter: PorterDuffColorFilter? = null; private var glowTintOf = 1
    private val addPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
    private fun buildMesh(w: Float, h: Float) {
        if (w == meshW && h == meshH && mVerts.isNotEmpty()) return
        meshW = w; meshH = h
        val r = radius
        val bevel = 20f * s + r * 0.4f
        fun axis(len: Float): FloatArray {
            val l = ArrayList<Float>()
            val b = minOf(bevel, len / 2f)
            for (k in 0..14) { val t = (k / 14f); val p = b * t * t; l += p; l += len - p }
            for (k in 1..9) l += len * k / 10f
            return l.filter { it in 0f..len }.distinct().sorted().toFloatArray()
        }
        val xs = axis(w); val ys = axis(h)
        val nx = xs.size; val ny = ys.size
        mVerts = FloatArray(nx * ny * 2); mOff0 = FloatArray(nx * ny * 2); mOff1 = FloatArray(nx * ny * 2); mTex = FloatArray(nx * ny * 2)
        val cx = w / 2f; val cy = h / 2f
        fun sdf(px: Float, py: Float): Float {
            val bx = w / 2f - r; val by = h / 2f - r
            val qx = kotlin.math.abs(px - cx) - bx; val qy = kotlin.math.abs(py - cy) - by
            val ox = maxOf(qx, 0f); val oy = maxOf(qy, 0f)
            return kotlin.math.sqrt(ox * ox + oy * oy) + minOf(maxOf(qx, qy), 0f) - r
        }
        var i = 0
        for (yy in ys) for (xx in xs) {
            mVerts[i] = xx; mVerts[i + 1] = yy
            val d = sdf(xx, yy)
            var gx = sdf(xx + 1f, yy) - sdf(xx - 1f, yy); var gy = sdf(xx, yy + 1f) - sdf(xx, yy - 1f)
            val gl = kotlin.math.sqrt(gx * gx + gy * gy).coerceAtLeast(1e-4f); gx /= gl; gy /= gl
            val t = (-d / bevel).coerceIn(0f, 1f)
            val lens = (1f - t) * (1f - t)
            val ex = -gx * lens * 16f * s; val ey = -gy * lens * 16f * s
            val lim = 10f * s
            mOff0[i] = ex - ((xx - cx) * 0.04f).coerceIn(-lim, lim); mOff0[i + 1] = ey - ((yy - cy) * 0.04f).coerceIn(-lim, lim)
            mOff1[i] = ex - ((xx - cx) * 0.06f).coerceIn(-lim, lim); mOff1[i + 1] = ey - ((yy - cy) * 0.06f).coerceIn(-lim, lim)
            i += 2
        }
        val idx = ArrayList<Short>()
        for (y in 0 until ny - 1) for (x in 0 until nx - 1) {
            val a = (y * nx + x).toShort(); val b = (y * nx + x + 1).toShort()
            val cc = ((y + 1) * nx + x).toShort(); val dd = ((y + 1) * nx + x + 1).toShort()
            idx += a; idx += b; idx += cc; idx += b; idx += dd; idx += cc
        }
        mIdx = idx.toShortArray()
    }
    private var mvKey = 0f; private var mvW = 0f; private var mvH = 0f
    private var mvTint: Shader? = null; private var mvGloss: Shader? = null; private var mvRim: Shader? = null
    private fun movingShaders(w: Float, h: Float) {
        val k = focusAmount
        if (mvTint != null && mvW == w && mvH == h && mvKey == k) return
        mvW = w; mvH = h; mvKey = k
        val cx = if (kind == Kind.FAV) w else 0f
        val cy = if (kind == Kind.FAV) 0f else h / 2
        val rr = if (kind == Kind.FAV) w * 1.15f else w * .75f
        val a = (0x48 + 0x30 * k).toInt()
        mvTint = RadialGradient(cx, cy, rr, intArrayOf((tint and 0xFFFFFF) or (a shl 24), tint and 0xFFFFFF), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
        mvGloss = LinearGradient(0f, 0f, 0f, h * .55f, 0x1CFFFFFF, 0, Shader.TileMode.CLAMP)
        mvRim = LinearGradient(0f, 0f, w, h, intArrayOf(0xCCFFFFFF.toInt(), 0x40FFFFFF, 0x26FFFFFF), floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP)
    }

    private fun doBake() {
        if (width > 4096 || height > 4096) return
        if (width > 1 && height > 1) {   // prepare the light layers used while moving
            GlassLight.light(width, height, radius, s, 0f); GlassLight.light(width, height, radius, s, 1f)
            if (kind != Kind.CHIP && kind != Kind.BAR) GlassLight.glow(width, height, radius, if (kind == Kind.FAV) 0 else 1)
        }
        if (!GlassGL.active || width < 2 || height < 2 || !isAttachedToWindow) return
        if (!getGlobalVisibleRect(visTmp)) return   // off screen: bake when it shows up
        val key = restKey()
        val xy = key.split(",")
        val x = xy[0].toFloat(); val y = xy[1].toFloat()
        val glow = when { chipLike -> 2; kind == Kind.FAV -> 0; else -> 1 }
        val want1 = true
        if (key != bakedKey || baked0 == null) {
            GlassGL.bake(GlassGL.Req(x, y, width, height, radius, tint, glow, 0f, s) { b ->
                if (b != null) {
                    if (restKey() != key) { b.recycle(); rebake(); return@Req }
                    baked0?.recycle(); baked0 = b; bakedKey = key; fadeInBake()
                }
            })
        }
        if (want1 && !chipLike && (key != bake1Key || baked1 == null)) {
            GlassGL.bake(GlassGL.Req(x, y, width, height, radius, tint, glow, 1f, s) { b ->
                if (b != null) { baked1?.recycle(); baked1 = b; bake1Key = key; invalidate() }
            })
        }
    }

    override fun onFocusChanged(gain: Boolean, direction: Int, prev: Rect?) {
        super.onFocusChanged(gain, direction, prev)
        val target = if (gain) (if (kind == Kind.CHIP || kind == Kind.BAR) 1.04f else 1.07f) else 1f
        // soft ease-out both ways, no overshoot bounce
        animate().scaleX(target).scaleY(target).setDuration(if (gain) 360 else 300)
            .setInterpolator(EASE)
            .setUpdateListener { invalidate() }.start()
        if (!gpu) translationZ = if (gain) 2f else 0f
        focusAnim?.cancel()
        focusAnim = ValueAnimator.ofFloat(focusAmount, if (gain) 1f else 0f).apply {
            duration = if (gain) 340 else 280
            interpolator = EASE
            addUpdateListener { focusAmount = it.animatedValue as Float; invalidate() }
            start()
        }
        if (gain && gpu && baked1 == null) rebake()
        if (gain && kind != Kind.CHIP && kind != Kind.BAR) {
            sheenAnim?.cancel()
            sheenAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 900; startDelay = 80
                interpolator = DecelerateInterpolator()
                addUpdateListener { sheen = it.animatedValue as Float; invalidate() }
                start()
            }
            onFocus?.invoke(this)
        } else if (gain) onFocus?.invoke(this)
        if (!gain) { sheenAnim?.cancel(); sheen = -1f }
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val f = isFocused
        rect.set(0f, 0f, w, h)
        val chipLike = kind == Kind.CHIP || kind == Kind.BAR
        if (frost) { drawFrost(c, w, h); drawContent(c, w, h, f, chipLike); return }
        val b0 = baked0
        if (gpu) {
            val stale = b0 == null || restKey() != bakedKey
            if (stale) { drawMoving(c, w, h, f, chipLike); rebake() }
            else {
                if (bakeFade < 1f) drawMoving(c, w, h, f, chipLike)
                drawBaked(c, b0!!, w, h, f, chipLike, bakeFade)
            }
        } else drawBody(c, w, h, f, chipLike)
        drawContent(c, w, h, f, chipLike)
    }


    /** Frosted look for rows on a glass panel (menus): fully blurred wallpaper, a soft light fill, a thin rim; focus = a light pill. */
    var frost = false
    private val frostPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun drawFrost(c: Canvas, w: Float, h: Float) {
        val k = focusAmount
        LiquidLens.draw(c, this, w, h, radius, s, null)
        rect.set(0f, 0f, w, h)
        if (k > 0f) { frostPaint.shader = null; frostPaint.style = Paint.Style.FILL; frostPaint.color = (((0xEE * k).toInt()) shl 24) or 0xF4F1EA; c.drawRoundRect(rect, radius, radius, frostPaint) }
    }
    private var bakeFade = 1f
    private var fadeAnim: ValueAnimator? = null
    private fun fadeInBake() {
        fadeAnim?.cancel()
        bakeFade = 0f
        fadeAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220
            addUpdateListener { bakeFade = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    /** While the tile moves (scroll, layout change): same look, computed on the fly. */
    private fun drawMoving(c: Canvas, w: Float, h: Float, f: Boolean, chipLike: Boolean) {
        rect.set(0f, 0f, w, h)
        buildMesh(w, h)
        val k = focusAmount
        for (j in mTex.indices) mTex[j] = mVerts[j] + mOff0[j] + (mOff1[j] - mOff0[j]) * k
        if (android.os.Build.VERSION.SDK_INT < 26) Backdrop.fillUnder(this, c, rect, radius) else {
            clipP.reset(); clipP.addRoundRect(rect, radius, radius, Path.Direction.CW)
            c.save(); c.clipPath(clipP)
            Backdrop.refractUnder(this, c, mVerts, mTex, mIdx)
            c.restore()
        }
        // darken a touch on the side away from the light, then add the exact baked light layer
        val iw = w.toInt(); val ih = h.toInt()
        if (iw > 1 && ih > 1) {
            val l0 = GlassLight.light(iw, ih, radius, s, 0f)
            val l1 = GlassLight.light(iw, ih, radius, s, 1f)
            addPaint.colorFilter = null
            addPaint.alpha = (255 * (1f - k)).toInt(); c.drawBitmap(l0, null, rect, addPaint)
            if (k > 0f) { addPaint.alpha = (255 * k).toInt(); c.drawBitmap(l1, null, rect, addPaint) }
            if (!chipLike) {
                val gm = GlassLight.glow(iw, ih, radius, if (kind == Kind.FAV) 0 else 1)
                if (glowTintOf != tint) { glowFilter = PorterDuffColorFilter(tint or (0xFF shl 24), PorterDuff.Mode.SRC_IN); glowTintOf = tint }
                addPaint.colorFilter = glowFilter
                addPaint.alpha = ((0.22f + 0.18f * k) * 255).toInt()
                c.drawBitmap(gm, null, rect, addPaint)
                addPaint.colorFilter = null
            }
            addPaint.alpha = 255
        }
        if (chipLike && focusAmount > 0f) { paint.shader = null; paint.color = 0xF4F1EA or ((0xE6 * focusAmount).toInt() shl 24); c.drawRoundRect(rect, radius, radius, paint) }
        rect.set(0f, 0f, w, h)
    }

    private fun drawBaked(c: Canvas, b0: Bitmap, w: Float, h: Float, f: Boolean, chipLike: Boolean, fade: Float) {
        val b1 = if (bake1Key == bakedKey) baked1 else null
        rect.set(0f, 0f, w, h)
        bmpPaint.alpha = ((if (b1 != null) 255 * (1f - focusAmount) else 255f) * fade).toInt()
        c.drawBitmap(b0, null, rect, bmpPaint)
        if (b1 != null && focusAmount > 0f) { bmpPaint.alpha = (255 * focusAmount * fade).toInt(); c.drawBitmap(b1, null, rect, bmpPaint) }
        bmpPaint.alpha = 255
        if (chipLike && focusAmount > 0f) {
            paint.shader = null; paint.color = 0xF4F1EA or ((0xE6 * focusAmount).toInt() shl 24)
            c.drawRoundRect(rect, radius, radius, paint)
        }
        if (sheen in 0f..1f) {
            val x = -w + sheen * 2.6f * w
            paint.shader = LinearGradient(x, 0f, x + w * .5f, h, intArrayOf(0, 0x55FFFFFF, 0), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, radius, radius, paint); paint.shader = null
        }
    }

    /** Cheap fallback glass (dialogs, or when the GPU renderer is off). */
    private fun drawBody(c: Canvas, w: Float, h: Float, f: Boolean, chipLike: Boolean) {
        // no clipPath: Android 7 does not scale a path clip with the focused tile, so its right and bottom edge were cut off
        // 1. glass body
        if (Backdrop.glassEnabled) Backdrop.blurUnder(this, c, rect, radius)
        else { paint.color = 0xCC1A2026.toInt(); c.drawRoundRect(rect, radius, radius, paint) }
        if (chipLike && f) {
            paint.shader = null; paint.color = 0xE6F4F1EA.toInt(); c.drawRoundRect(rect, radius, radius, paint)
        } else {
            paint.shader = LinearGradient(0f, 0f, w, h,
                if (f) 0x66FFFFFF else 0x33FFFFFF, if (f) 0x24FFFFFF else 0x0DFFFFFF, Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, radius, radius, paint)
        }
        // 2. colour light from the corner (app colour)
        if (!chipLike) {
            val cx = if (kind == Kind.FAV) w else 0f
            val cy = if (kind == Kind.FAV) 0f else h / 2
            val rr = if (kind == Kind.FAV) w * 1.15f else w * .75f
            paint.shader = RadialGradient(cx, cy, rr, intArrayOf((tint and 0xFFFFFF) or (if (f) 0xB0000000.toInt() else 0x90000000.toInt()), tint and 0xFFFFFF), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, radius, radius, paint)
        }
        // 3. specular highlight along the top
        paint.shader = LinearGradient(0f, 0f, 0f, h * .55f, if (chipLike && f) 0 else 0x40FFFFFF, 0, Shader.TileMode.CLAMP)
        c.drawRoundRect(rect, radius, radius, paint)
        // 4. sheen sweep on focus
        if (sheen in 0f..1f) {
            val x = -w + sheen * 2.6f * w
            paint.shader = LinearGradient(x, 0f, x + w * .5f, h, intArrayOf(0, 0x55FFFFFF, 0), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, radius, radius, paint)
        }
        paint.shader = null

        // 5. rim
        border.strokeWidth = (if (f) 3f else 1.5f) * s
        border.color = if (f) 0xE6FFFFFF.toInt() else 0x55FFFFFF
        rect.inset(border.strokeWidth / 2, border.strokeWidth / 2)
        c.drawRoundRect(rect, radius, radius, border)
        rect.set(0f, 0f, w, h)
    }

    private fun drawContent(c: Canvas, w: Float, h: Float, f: Boolean, chipLike: Boolean) {
        // 6. content
        val dark = chipLike && f
        val textCol = if (dark) 0xFF111111.toInt() else Color.WHITE
        when (kind) {
            Kind.FAV -> {
                drawIcon(c, (w - 78 * s).toInt(), (18 * s).toInt(), (58 * s).toInt(), tint2, f)
                if (hotkey.isNotEmpty()) text(c, hotkey, 22 * s, 36 * s, 17 * s, true, 0x99FFFFFF.toInt(), w)
                text(c, title, 22 * s, h - 46 * s, 26 * s, true, textCol, w - 44 * s)
                text(c, sub, 22 * s, h - 20 * s, 17 * s, false, 0xD9FFFFFF.toInt(), w - 44 * s)
            }
            Kind.SMALL, Kind.WIDE -> {
                val isz = if (kind == Kind.WIDE) 50 * s else 38 * s
                val ix = if (kind == Kind.WIDE) 32 * s else 30 * s
                drawIcon(c, ix.toInt(), ((h - isz) / 2).toInt(), isz.toInt(), if (kind == Kind.WIDE) tint2 else Color.WHITE, f)
                val tx = if (kind == Kind.WIDE) 104 * s else 90 * s
                text(c, title, tx, h / 2 - 2 * s, (if (kind == Kind.WIDE) 24 else 22) * s, true, textCol, w - tx - 20 * s)
                text(c, sub, tx, h / 2 + 24 * s, 16 * s, false, 0xD9FFFFFF.toInt(), w - tx - 20 * s)
                if (badge.isNotEmpty()) {
                    paint.color = 0xFF4BE08A.toInt()
                    c.drawCircle(w - 30 * s, h / 2, 8 * s, paint)
                }
            }
            Kind.CHIP, Kind.BAR -> {
                val isz = 28 * s
                drawIcon(c, (if (title.isEmpty()) (w - isz) / 2 else 24 * s).toInt(), ((h - isz) / 2).toInt(), isz.toInt(), if (dark) 0xFF1F6FA8.toInt() else Color.WHITE, f)
                if (title.isNotEmpty()) text(c, title, if (icon == null) 30 * s else 66 * s, h / 2 + 8 * s, 22 * s, kind == Kind.CHIP, if (kind == Kind.BAR && !f) 0xC0FFFFFF.toInt() else textCol, w - 90 * s)
            }
        }
    }

    private fun drawIcon(c: Canvas, x: Int, y: Int, size: Int, col: Int, focused: Boolean) {
        val d = icon ?: return
        d.setBounds(x, y - (if (focused && kind == Kind.FAV) (3 * s).toInt() else 0), x + size, y + size - (if (focused && kind == Kind.FAV) (3 * s).toInt() else 0))
        if (iconIsGlyph) d.setTint(col) else d.setTintList(null)
        d.draw(c)
    }

    private fun text(c: Canvas, t: String, x: Float, y: Float, size: Float, bold: Boolean, col: Int, maxW: Float) {
        tp.textSize = size
        tp.typeface = Fonts.of(bold)
        tp.color = col
        tp.setShadowLayer(if (col == Color.WHITE) 6 * s else 0f, 0f, 1 * s, 0x59000000)
        val e = TextUtils.ellipsize(t, tp, max(10f, maxW), TextUtils.TruncateAt.END).toString()
        c.drawText(e, x, y, tp)
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        if (kind == Kind.CHIP) setMeasuredDimension(preferredWidth(), MeasureSpec.getSize(hSpec))
        else super.onMeasure(wSpec, hSpec)
    }

    fun preferredWidth(): Int {
        tp.textSize = 22 * s
        tp.typeface = Fonts.bold
        return if (title.isEmpty()) (64 * s).toInt() else (66 * s + tp.measureText(title) + 28 * s).toInt()
    }
}

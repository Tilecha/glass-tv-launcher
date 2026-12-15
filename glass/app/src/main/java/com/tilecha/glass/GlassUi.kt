package com.tilecha.glass

import android.app.Activity
import android.content.Context
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView

/**
 * The home screen's look for secondary screens (installer, task manager): the same landscape behind,
 * glass panels made of the same Tile, chips and bars that behave like the ones on the home screen.
 * The landscape must fill the screen from (0,0): the glass reads the backdrop by screen position.
 */
object GlassUi {
    fun scale(a: Activity) = maxOf(a.resources.displayMetrics.widthPixels, a.resources.displayMetrics.heightPixels) / 1920f

    fun root(a: Activity): FrameLayout {
        val dm = a.resources.displayMetrics
        val sw = maxOf(dm.widthPixels, dm.heightPixels); val sh = minOf(dm.widthPixels, dm.heightPixels)
        if (Backdrop.sharp == null || Backdrop.w != sw) {
            val p = a.getSharedPreferences("glass", Context.MODE_PRIVATE)
            Backdrop.build(sw, sh, Themes.current(p))
        }
        a.window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        return FrameLayout(a).apply {
            setBackgroundColor(0xFF0B0D12.toInt())
            clipChildren = false
            addView(ImageView(a).apply { setImageBitmap(Backdrop.sharp); scaleType = ImageView.ScaleType.FIT_XY }, FrameLayout.LayoutParams(-1, -1))
            // a little more shade than home: these screens are mostly text
            addView(View(a).apply { setBackgroundColor(0x40000000) }, FrameLayout.LayoutParams(-1, -1))
        }
    }

    /** A glass card to put content on (not focusable itself). */
    fun panel(ctx: Context, S: Float, tint: Int = 0xFF8FA3C0.toInt()): FrameLayout = FrameLayout(ctx).apply {
        clipChildren = false; clipToPadding = false
        addView(Tile(ctx, Tile.Kind.WIDE, S).apply { isFocusable = false; isClickable = false; this.tint = tint; icon = null }, FrameLayout.LayoutParams(-1, -1))
    }
    fun panelTile(p: FrameLayout) = p.getChildAt(0) as Tile

    /** A pill button like the header chips on the home screen. */
    fun chip(ctx: Context, S: Float, label: String, icon: Int = 0, click: () -> Unit) = Tile(ctx, Tile.Kind.CHIP, S).apply {
        title = label; if (icon != 0) this.icon = ctx.getDrawable(icon)
        isFocusable = true; isClickable = true
        setOnClickListener { click() }
    }

    fun text(ctx: Context, S: Float, size: Number, color: Int = Color.WHITE, bold: Boolean = false) = TextView(ctx).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat() * S)
        setTextColor(color)
        typeface = Fonts.of(bold)
        setShadowLayer(8 * S, 0f, 1 * S, 0x66000000)
        includeFontPadding = false
    }

    /** Glass over video (nothing to blur there): the GlassDialog panel, smoked glass with a light top edge. */
    fun solid(S: Float, radius: Float, stroke: Int = 0x40FFFFFF): android.graphics.drawable.Drawable {
        val r = radius * S
        val body = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xE6262C38.toInt(), 0xE6141820.toInt())).apply { cornerRadius = r; setStroke(maxOf(1, (2 * S).toInt()), stroke) }
        val sheen = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0x26FFFFFF, 0x00FFFFFF, 0x00FFFFFF)).apply { cornerRadius = r }
        return android.graphics.drawable.LayerDrawable(arrayOf(body, sheen))
    }

    fun lp(w: Int, h: Int) = ViewGroup.MarginLayoutParams(w, h)
}

/**
 * Frosted glass for a moving panel (GlassDialog): the blurred wallpaper that is behind [v] on screen,
 * a light smoke for legible text, a bright top edge and a thin rim. No opaque fill.
 */
class FrostDrawable(private val v: View, private val S: Float, radius: Float) : android.graphics.drawable.Drawable() {
    private val r = radius * S
    private val rect = android.graphics.RectF()
    private val loc = IntArray(2)
    private val m = android.graphics.Matrix()
    private val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
    private var shader: android.graphics.BitmapShader? = null; private var of: android.graphics.Bitmap? = null

    override fun draw(c: android.graphics.Canvas) {
        val b = bounds; rect.set(b)
        val bb = Backdrop.blurred
        if (bb != null) {
            if (of !== bb) { shader = android.graphics.BitmapShader(bb, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP); of = bb }
            v.getLocationOnScreen(loc)
            val sx = if (v.scaleX == 0f) 1f else v.scaleX; val sy = if (v.scaleY == 0f) 1f else v.scaleY
            m.setScale(Backdrop.w.toFloat() / bb.width, Backdrop.h.toFloat() / bb.height)
            m.postTranslate(-loc[0].toFloat(), -loc[1].toFloat()); m.postScale(1f / sx, 1f / sy)
            shader!!.setLocalMatrix(m)
            p.shader = shader; p.alpha = 255; c.drawRoundRect(rect, r, r, p); p.shader = null
        }
        // smoke: keeps white text readable on light wallpapers
        p.shader = android.graphics.LinearGradient(0f, rect.top, 0f, rect.bottom, 0x8C1A2030.toInt(), 0xA6101420.toInt(), android.graphics.Shader.TileMode.CLAMP)
        c.drawRoundRect(rect, r, r, p)
        // light from above
        p.shader = android.graphics.LinearGradient(0f, rect.top, 0f, rect.top + rect.height() * .45f, 0x30FFFFFF, 0x00FFFFFF, android.graphics.Shader.TileMode.CLAMP)
        c.drawRoundRect(rect, r, r, p)
        // rim: bright at the top left, fading towards the bottom right
        p.style = android.graphics.Paint.Style.STROKE; p.strokeWidth = maxOf(1f, 1.6f * S)
        rect.inset(p.strokeWidth / 2, p.strokeWidth / 2)
        p.shader = android.graphics.LinearGradient(rect.left, rect.top, rect.right, rect.bottom, 0x8CFFFFFF.toInt(), 0x1EFFFFFF, android.graphics.Shader.TileMode.CLAMP)
        c.drawRoundRect(rect, r, r, p)
        p.shader = null; p.style = android.graphics.Paint.Style.FILL
    }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/**
 * Liquid glass drawn on the fly over any picture of the screen: the picture under the shape slightly magnified (lens),
 * a band at the rim refracting it the other way, light from above, shade below and a specular rim.
 * [src] covers the whole screen (any size); null = the wallpaper.
 */
object LiquidLens {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val m = android.graphics.Matrix()
    private val loc = IntArray(2)
    private val r = android.graphics.RectF()
    private var soft: android.graphics.Bitmap? = null; private var softGen = -1

    /** The wallpaper, a little soft (glass is not a window). */
    fun wallpaper(): android.graphics.Bitmap? {
        if (softGen != Backdrop.gen || soft == null) {
            val sc = Backdrop.scene ?: Backdrop.sharp ?: return Backdrop.blurred
            soft = soften(sc); softGen = Backdrop.gen
        }
        return soft
    }
    fun soften(b: android.graphics.Bitmap): android.graphics.Bitmap =
        android.graphics.Bitmap.createScaledBitmap(b, maxOf(1, b.width / 4), maxOf(1, b.height / 4), true).let {
            val c = if (it.isMutable) it else it.copy(android.graphics.Bitmap.Config.ARGB_8888, true)
            repeat(2) { _ -> Backdrop.boxBlur(c, 2) }; c
        }

    private fun shader(src: android.graphics.Bitmap, v: View, cx: Float, cy: Float, zoom: Float): BitmapShader {
        val sh = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        v.getLocationOnScreen(loc)
        val sx = if (v.scaleX == 0f) 1f else v.scaleX
        val dm = v.resources.displayMetrics
        m.setScale(maxOf(dm.widthPixels, dm.heightPixels).toFloat() / src.width, minOf(dm.widthPixels, dm.heightPixels).toFloat() / src.height)
        m.postTranslate(-loc[0].toFloat(), -loc[1].toFloat()); m.postScale(1f / sx, 1f / sx)
        m.postScale(zoom, zoom, cx, cy)
        sh.setLocalMatrix(m); return sh
    }

    fun draw(c: Canvas, v: View, w: Float, h: Float, radius: Float, S: Float, src: android.graphics.Bitmap?, tint: Int = 0x14FFFFFF, smoke: Int = 0x38101420) {
        val img = src ?: wallpaper()
        r.set(0f, 0f, w, h); val cx = w / 2; val cy = h / 2
        p.style = Paint.Style.FILL
        if (img != null) {
            // lens: what is under it, magnified
            p.shader = shader(img, v, cx, cy, 1.10f); c.drawRoundRect(r, radius, radius, p)
            // rim band: refracted the other way, so the edge bends the picture
            val band = minOf(14f * S, h / 4)
            p.style = Paint.Style.STROKE; p.strokeWidth = band
            p.shader = shader(img, v, cx, cy, 0.86f)
            r.inset(band / 2, band / 2); c.drawRoundRect(r, maxOf(0f, radius - band / 2), maxOf(0f, radius - band / 2), p)
            r.set(0f, 0f, w, h); p.style = Paint.Style.FILL
        }
        p.shader = null; p.color = smoke; c.drawRoundRect(r, radius, radius, p)
        p.color = tint; c.drawRoundRect(r, radius, radius, p)
        // light from above, shade below
        p.shader = LinearGradient(0f, 0f, 0f, h * .5f, 0x38FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP); c.drawRoundRect(r, radius, radius, p)
        p.shader = LinearGradient(0f, h * .6f, 0f, h, 0x00000000, 0x26000000, Shader.TileMode.CLAMP); c.drawRoundRect(r, radius, radius, p)
        // specular rim: bright top left, a softer bounce at the bottom right
        p.style = Paint.Style.STROKE; p.strokeWidth = maxOf(1f, 1.6f * S)
        r.inset(p.strokeWidth / 2, p.strokeWidth / 2)
        p.shader = LinearGradient(0f, 0f, w * .7f, h, 0xD9FFFFFF.toInt(), 0x0AFFFFFF, Shader.TileMode.CLAMP); c.drawRoundRect(r, radius, radius, p)
        p.shader = LinearGradient(w, h, w * .45f, 0f, 0x55FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP); c.drawRoundRect(r, radius, radius, p)
        p.shader = null; p.style = Paint.Style.FILL
    }
}

/** A view background drawn as liquid glass ([src] = picture of the screen under it, null = wallpaper). */
class LensDrawable(private val v: View, private val S: Float, private val radius: Float, private val tint: Int, var src: android.graphics.Bitmap? = null, private val smoke: Int = 0x38101420) : android.graphics.drawable.Drawable() {
    override fun draw(c: Canvas) { val b = bounds; c.save(); c.translate(b.left.toFloat(), b.top.toFloat()); LiquidLens.draw(c, v, b.width().toFloat(), b.height().toFloat(), radius * S, S, src, tint, smoke); c.restore() }
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

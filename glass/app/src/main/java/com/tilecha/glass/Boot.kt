package com.tilecha.glass

import android.content.Context
import android.graphics.*
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * The boot screen inside Glass, the same picture as the boot animation (..\bootanim\BootGen.java):
 * drifting colour blobs behind a thin "Glass" wordmark with a light sweep and a hairline loader.
 * Shown while the system is still starting (user storage locked), so the TV goes boot animation -> this -> home
 * without the stock launcher in between. Draws only while attached; about 3 s per loop.
 */
class BootView(ctx: Context) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t0 = System.nanoTime()
    private val rect = RectF()
    private val font = Fonts.light

    private fun ease(x: Float) = if (x < .5f) 4 * x * x * x else 1 - (-2 * x + 2).toDouble().pow(3.0).toFloat() / 2

    private fun blob(c: Canvas, x: Float, y: Float, r: Float, col: Int, a: Int) {
        p.shader = RadialGradient(x, y, r, intArrayOf(col and 0xFFFFFF or (a shl 24), col and 0xFFFFFF or ((a / 3) shl 24), col and 0xFFFFFF),
            floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r, p); p.shader = null
    }

    override fun onDraw(c: Canvas) {
        val s = width / 1280f
        val t = ((System.nanoTime() - t0) / 1e9f / 3f) % 1f
        val T = t * 2 * PI
        c.drawColor(0xFF0B0D12.toInt())
        c.save(); c.scale(s, s)
        blob(c, (640 + 520 * cos(T)).toFloat(), (360 + 240 * sin(2 * T)).toFloat(), 230f, 0xFF7A4D, 150)
        blob(c, (640 + 520 * cos(T + 2.1)).toFloat(), (360 + 240 * sin(2 * T + 3.1)).toFloat(), 210f, 0x6B8CFF, 150)
        blob(c, (640 + 520 * cos(T + 4.2)).toFloat(), (360 + 240 * sin(2 * T + 6.2)).toFloat(), 180f, 0xF0B48A, 150)
        blob(c, (640 + 420 * cos(-T + 1.0)).toFloat(), (360 + 200 * sin(-3 * T + 1.5)).toFloat(), 150f, 0xB36BFF, 150)
        // thin wordmark with a soft glow and a warm light sweeping through it (no card)
        val cx = 640f; val cy = 360f
        p.typeface = font; p.textSize = 132f; p.letterSpacing = .06f; p.textAlign = Paint.Align.CENTER
        val base = cy + 36
        p.color = 0x14FFECD6; p.style = Paint.Style.STROKE; p.strokeJoin = Paint.Join.ROUND
        for (k in 0 until 4) { p.strokeWidth = 16f - k * 4; c.drawText("Glass", cx, base, p) }
        p.style = Paint.Style.FILL
        val sw = -260 + ease(t) * 1800
        p.shader = LinearGradient(sw - 70, sw * .32f - 70 * .32f, sw + 70, sw * .32f + 70 * .32f,
            intArrayOf(0xF2E6ECF7.toInt(), 0xFFFFD6AA.toInt(), 0xF2E6ECF7.toInt()), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
        c.drawText("Glass", cx, base, p); p.shader = null
        p.letterSpacing = 0f; p.textAlign = Paint.Align.LEFT
        // hairline loader
        val lx = cx - 130; val ly = cy + 84; val lw = 260f
        p.color = 0x22FFFFFF; rect.set(lx, ly - .75f, lx + lw, ly + .75f); c.drawRect(rect, p)
        val bx = lx + ease(t) * lw
        p.shader = LinearGradient(bx - 90, 0f, bx, 0f, 0x00FFFFFF, 0xEBFFFFFF.toInt(), Shader.TileMode.CLAMP)
        rect.set(maxOf(lx, bx - 90), ly - .75f, bx, ly + .75f); c.drawRect(rect, p); p.shader = null
        val glow = 1f - abs(2 * t - 1) * .7f
        p.shader = RadialGradient(bx, ly, 12f, (((220 * glow).toInt()) shl 24) or 0xFFE6C8, 0x00FFE6C8, Shader.TileMode.CLAMP)
        c.drawCircle(bx, ly, 12f, p); p.shader = null
        c.restore()
        if (isAttachedToWindow && visibility == VISIBLE) postInvalidateDelayed(33)
    }
}

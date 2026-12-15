package com.tilecha.glass

import android.content.Context
import android.graphics.*
import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Glass keyboard: glass keys over a blurred picture of the screen, driven by the remote (arrows + OK),
 * the air mouse or touch. Russian, Ukrainian, English and symbols; mic key = voice typing (Groq / Gemini).
 */
class GlassKeyboard : InputMethodService() {
    private lateinit var kv: KeysView
    private val ui = Handler(Looper.getMainLooper())
    private var rec: VoiceRec? = null

    override fun onCreateInputView(): View { kv = KeysView(this); return kv }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        kv.shift = info.inputType and android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES != 0 && (currentInputConnection?.getTextBeforeCursor(1, 0).isNullOrEmpty())
        kv.numbers = (info.inputType and android.text.InputType.TYPE_MASK_CLASS) in setOf(android.text.InputType.TYPE_CLASS_NUMBER, android.text.InputType.TYPE_CLASS_PHONE)
        kv.layoutKeys()
        // glass: the screen under the keyboard, blurred (through our accessibility service, when it is on)
        GlassAccess.inst?.blurredScreen { b -> kv.under = b?.first; kv.invalidate() }
    }
    override fun onFinishInputView(finishingInput: Boolean) { super.onFinishInputView(finishingInput); rec?.cancel(); rec = null; kv.listening = false }
    override fun onEvaluateFullscreenMode() = false

    /** Remote keys while the keyboard is up: arrows move between keys, OK presses the focused one. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!isInputViewShown) return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> { kv.move(0, -1); return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { kv.move(0, 1); return true }
            KeyEvent.KEYCODE_DPAD_LEFT -> { kv.move(-1, 0); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { kv.move(1, 0); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> { kv.pressFocused(); return true }
            KeyEvent.KEYCODE_BACK -> { if (event.repeatCount == 0) { requestHideSelf(0); return true } }
            KeyEvent.KEYCODE_DEL -> { key("⌫"); return true }
        }
        return super.onKeyDown(keyCode, event)
    }
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (isInputViewShown && keyCode in setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER)) return true
        return super.onKeyUp(keyCode, event)
    }

    fun key(k: String) {
        val ic = currentInputConnection ?: return
        when (k) {
            "⌫" -> { val sel = ic.getSelectedText(0); if (!sel.isNullOrEmpty()) ic.commitText("", 1) else ic.deleteSurroundingText(1, 0) }
            "⇧" -> { kv.shift = !kv.shift; kv.layoutKeys() }
            "123" -> { kv.numbers = true; kv.layoutKeys() }
            "АБВ", "ABC" -> { kv.numbers = false; kv.layoutKeys() }
            "🌐" -> { kv.nextLang(); kv.layoutKeys() }
            "␣" -> ic.commitText(" ", 1)
            "⏎" -> {
                val action = currentInputEditorInfo.imeOptions and EditorInfo.IME_MASK_ACTION
                if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED && currentInputEditorInfo.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0) ic.performEditorAction(action)
                else if (action == EditorInfo.IME_ACTION_UNSPECIFIED && currentInputEditorInfo.inputType and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE == 0) ic.performEditorAction(EditorInfo.IME_ACTION_GO)
                else { ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)); ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)) }
            }
            "🎤" -> voice()
            "✕" -> requestHideSelf(0)
            else -> {
                ic.commitText(k, 1)
                if (kv.shift && !kv.numbers) { kv.shift = false; kv.layoutKeys() }
            }
        }
    }

    /** Voice typing: records until the speaker stops, then types what was said. */
    private fun voice() {
        rec?.let { it.stop(); return }
        val p = getSharedPreferences("glass", Context.MODE_PRIVATE)
        kv.listening = true; kv.invalidate()
        rec = VoiceRec({ lv -> ui.post { kv.level = lv; kv.invalidate() } }) { wav ->
            rec = null
            ui.post { kv.listening = false; kv.invalidate() }
            if (wav == null) return@VoiceRec
            thread {
                val t = try { Gemini.transcribe(p, p.getString("gemini_key", "")?.trim().orEmpty(), wav) } catch (e: Exception) { "" }
                if (t.isNotBlank()) ui.post { currentInputConnection?.commitText(t, 1) }
            }
        }.also { it.start() }
    }
}

class KeysView(private val ime: GlassKeyboard) : View(ime) {
    private class K(val label: String, val w: Float, var r: RectF = RectF())
    private var rows = listOf<List<K>>()
    private var fr = 1; private var fc = 4   // focused key (row, column)
    var shift = false; var numbers = false; var listening = false; var level = 0f
    var under: Bitmap? = null
    private val prefs = ime.getSharedPreferences("glass", Context.MODE_PRIVATE)
    private var lang = prefs.getString("kb_lang", null) ?: prefs.getString("lang", "ru") ?: "ru"
    private val S = resources.displayMetrics.widthPixels / 1280f
    private val mic = ime.getDrawable(R.drawable.ic_mic)!!.mutate()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Fonts.of(false); textAlign = Paint.Align.CENTER }

    init { isFocusable = false; layoutKeys() }

    fun nextLang() { lang = when (lang) { "ru" -> "uk"; "uk" -> "en"; else -> "ru" }; prefs.edit().putString("kb_lang", lang).apply() }

    fun layoutKeys() {
        val letters = when (lang) {
            "uk" -> listOf("йцукенгшщзхї", "фівапролджє", "ячсмитьбю")
            "en" -> listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
            else -> listOf("йцукенгшщзхъ", "фывапролджэ", "ячсмитьбю")
        }
        val sym = listOf("1234567890", "@#₴\$%&-+()/", "*\"':;!?,.")
        val src = if (numbers) sym else letters
        fun row(s: String) = s.map { K(if (shift && !numbers) it.uppercase() else it.toString(), 1f) }
        val r3 = listOf(K("⇧", 1.4f)) + row(src[2]) + listOf(K("⌫", 1.4f))
        val bottom = listOf(K(if (numbers) (if (lang == "en") "ABC" else "АБВ") else "123", 1.3f), K("🌐", 1f), K("🎤", 1f), K("␣", 4f), K(",", 1f), K(".", 1f), K("⏎", 1.6f), K("✕", 1f))
        rows = listOf(row(src[0]), row(src[1]), r3, bottom)
        fr = fr.coerceIn(0, rows.size - 1); fc = fc.coerceIn(0, rows[fr].size - 1)
        requestLayout(); place(); invalidate()
    }

    override fun onMeasure(wm: Int, hm: Int) = setMeasuredDimension(MeasureSpec.getSize(wm), (290 * S).toInt())
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { place() }

    private fun place() {
        if (width == 0) return
        val padX = 70 * S; val top = 26 * S; val gap = 9 * S
        val kh = (height - top - 22 * S - gap * (rows.size - 1)) / rows.size
        val unit = (width - 2 * padX - gap * 11) / 12f   // 12 keys fill a row
        rows.forEachIndexed { ri, row ->
            val total = row.sumOf { it.w.toDouble() }.toFloat() * unit + gap * (row.size - 1)
            var x = (width - total) / 2; val y = top + ri * (kh + gap)
            for (k in row) { k.r = RectF(x, y, x + k.w * unit, y + kh); x += k.w * unit + gap }
        }
    }

    fun move(dx: Int, dy: Int) {
        if (dy != 0) {
            val cx = rows[fr][fc].r.centerX()
            val nr = (fr + dy).coerceIn(0, rows.size - 1)
            if (nr != fr) { fr = nr; fc = rows[fr].indices.minByOrNull { abs(rows[fr][it].r.centerX() - cx) } ?: 0 }
        } else fc = (fc + dx).let { if (it < 0) rows[fr].size - 1 else if (it >= rows[fr].size) 0 else it }
        invalidate()
    }
    fun pressFocused() { ime.key(rows[fr][fc].label) }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val hit = rows.withIndex().firstNotNullOfOrNull { (ri, row) -> row.indexOfFirst { it.r.contains(e.x, e.y) }.takeIf { it >= 0 }?.let { ri to it } }
        if (hit != null) { fr = hit.first; fc = hit.second; invalidate() }
        if (e.action == MotionEvent.ACTION_UP && hit != null) pressFocused()
        return true
    }
    override fun onHoverEvent(e: MotionEvent): Boolean {   // the air mouse: the key under the pointer lights up
        rows.withIndex().firstNotNullOfOrNull { (ri, row) -> row.indexOfFirst { it.r.contains(e.x, e.y) }.takeIf { it >= 0 }?.let { ri to it } }
            ?.let { if (it.first != fr || it.second != fc) { fr = it.first; fc = it.second; invalidate() } }
        return true
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        // the panel: blurred screen under it, smoke, light from above, a bright top rim
        p.style = Paint.Style.FILL; p.color = Color.WHITE   // a shader is drawn with the paint's alpha: start from opaque
        val u = under
        if (u != null) {
            val sh = BitmapShader(u, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val loc = IntArray(2); getLocationOnScreen(loc)
            val m = Matrix(); val dm = resources.displayMetrics
            m.setScale(dm.widthPixels.toFloat() / u.width, dm.heightPixels.toFloat() / u.height); m.postTranslate(-loc[0].toFloat(), -loc[1].toFloat())
            sh.setLocalMatrix(m); p.shader = sh; c.drawRect(0f, 0f, w, h, p); p.shader = null
        }
        // opaque enough that the app under it never shows through the keys
        p.shader = LinearGradient(0f, 0f, 0f, h, if (u != null) 0xC8121620.toInt() else 0xF2121620.toInt(), 0xF50A0C12.toInt(), Shader.TileMode.CLAMP); c.drawRect(0f, 0f, w, h, p)
        p.shader = LinearGradient(0f, 0f, 0f, 40 * S, 0x30FFFFFF, 0, Shader.TileMode.CLAMP); c.drawRect(0f, 0f, w, 40 * S, p); p.shader = null
        p.color = 0x66FFFFFF; c.drawRect(0f, 0f, w, maxOf(1f, 1.2f * S), p)
        val rad = 12 * S
        rows.forEachIndexed { ri, row -> row.forEachIndexed { ci, k ->
            val f = ri == fr && ci == fc
            val r = k.r
            val special = k.label.length > 1 || k.label in setOf("⇧", "⌫", "⏎", "␣", "🌐", "🎤", "✕")
            p.style = Paint.Style.FILL
            if (f) { p.color = 0xF0F4F1EA.toInt(); c.drawRoundRect(r, rad, rad, p) }
            else {
                p.color = if (k.label == "🎤" && listening) 0x66E05A6B else if (special) 0x14FFFFFF else 0x22FFFFFF; c.drawRoundRect(r, rad, rad, p)
                p.color = Color.WHITE; p.shader = LinearGradient(0f, r.top, 0f, r.top + r.height() * .55f, 0x2EFFFFFF, 0, Shader.TileMode.CLAMP); c.drawRoundRect(r, rad, rad, p); p.shader = null
                p.style = Paint.Style.STROKE; p.strokeWidth = maxOf(1f, 1.1f * S)
                p.shader = LinearGradient(r.left, r.top, r.right, r.bottom, 0x8CFFFFFF.toInt(), 0x10FFFFFF, Shader.TileMode.CLAMP); c.drawRoundRect(r, rad, rad, p); p.shader = null
                p.style = Paint.Style.FILL
            }
            val label = when (k.label) { "␣" -> when (lang) { "uk" -> "українська"; "en" -> "English"; else -> "русский" }; "🌐" -> lang.uppercase(); "🎤" -> if (listening) "●" else "🎤"; else -> k.label }
            tp.textSize = (if (k.label == "␣" || k.label == "🌐") 17 else if (special) 20 else 24) * S
            tp.color = if (f) 0xFF15181F.toInt() else if (k.label == "␣") 0x99FFFFFF.toInt() else Color.WHITE
            tp.typeface = Fonts.of(!special)
            if (k.label == "🎤" && !listening) { val ic = mic; val s2 = (26 * S).toInt(); ic.setBounds((r.centerX() - s2 / 2).toInt(), (r.centerY() - s2 / 2).toInt(), (r.centerX() + s2 / 2).toInt(), (r.centerY() + s2 / 2).toInt()); ic.setTint(if (f) 0xFF15181F.toInt() else Color.WHITE); ic.draw(c) }
            else c.drawText(label, r.centerX(), r.centerY() - (tp.descent() + tp.ascent()) / 2, tp)
        } }
        if (listening) {   // the voice level under the keys
            p.color = 0xFFE59BFF.toInt(); val lw = (w - 140 * S) * (0.05f + level * 0.95f)
            c.drawRoundRect((w - lw) / 2, h - 12 * S, (w + lw) / 2, h - 8 * S, 2 * S, 2 * S, p)
        }
    }
}

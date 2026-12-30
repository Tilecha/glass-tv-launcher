package com.tilecha.glass

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import kotlin.math.roundToInt

/**
 * Launcher-styled replacement for AlertDialog: dimmed backdrop, a frosted panel and glass rows (same Tile as the home screen).
 * One instance lives in the activity's root. Menus opened from a menu form a stack: Back returns to the previous one.
 */
class GlassDialog(ctx: Context, private val S: Float) : FrameLayout(ctx) {
    private fun d(v: Number) = (v.toFloat() * S).roundToInt()
    private val panel = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val head = TextView(ctx)
    private val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
    private val scroll = ScrollView(ctx).apply { isVerticalScrollBarEnabled = false; clipChildren = false; clipToPadding = false; isFillViewport = false }
    private var returnFocus: View? = null
    var onClosed: (() -> Unit)? = null
    var onOpened: (() -> Unit)? = null

    private class Entry(val title: String, val show: (Int) -> Unit) { var focus = 0 }
    private val stack = ArrayList<Entry>()
    private var restoring = false
    private var picking = false
    private val ease = PathInterpolator(0.2f, 0f, 0f, 1f)

    init {
        visibility = View.GONE
        isClickable = true; isFocusable = false
        setBackgroundColor(0x66000000)
        panel.background = FrostDrawable(panel, S, 34f)
        panel.setPadding(d(16), d(34), d(16), d(26))
        head.setTextSize(TypedValue.COMPLEX_UNIT_PX, 34 * S); head.setTextColor(Color.WHITE)
        head.typeface = Fonts.bold
        panel.addView(head, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = d(14); leftMargin = d(32) })
        body.setPadding(d(26), d(10), d(26), d(10))
        scroll.addView(body)
        panel.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        addView(panel, LayoutParams(d(820), -2, Gravity.CENTER))
    }

    /** Keep remote navigation inside this overlay. */
    override fun focusSearch(focused: View?, direction: Int): View? {
        val next = super.focusSearch(focused, direction)
        var v: View? = next
        while (v != null) { if (v === this) return next; v = v.parent as? View }
        return focused
    }

    private var closing = false
    val isOpen get() = visibility == View.VISIBLE && !closing

    private fun place(top: Boolean) {
        panel.layoutParams = (panel.layoutParams as LayoutParams).apply {
            gravity = if (top) Gravity.TOP or Gravity.CENTER_HORIZONTAL else Gravity.CENTER; topMargin = if (top) d(60) else 0
        }
    }

    private fun focusedRow(): Int = body.focusedChild?.let { body.indexOfChild(it) }?.coerceAtLeast(0) ?: 0

    private fun open(title: String, entry: Entry) {
        val wasOpen = isOpen || picking
        if (!restoring) {
            if (!wasOpen) stack.clear() else if (!picking) stack.lastOrNull()?.focus = focusedRow()   // a pick already saved it
            if (stack.lastOrNull()?.title == title) stack.removeAt(stack.size - 1)   // the same menu redrawn after a toggle
            stack += entry
        }
        picking = false
        onOpened?.invoke()
        if (returnFocus == null) returnFocus = (context as? android.app.Activity)?.currentFocus
        head.text = title
        body.removeAllViews()
        if (closing) { closing = false; animate().cancel(); visibility = View.GONE }
        if (!isOpen) {
            visibility = View.VISIBLE
            if (!wasOpen) {
                alpha = 0f; panel.scaleX = 0.94f; panel.scaleY = 0.94f; panel.translationY = d(18).toFloat()
                animate().alpha(1f).setDuration(260).setInterpolator(ease).start()
                panel.animate().scaleX(1f).scaleY(1f).translationY(0f).setDuration(320).setInterpolator(ease).withEndAction { panel.invalidate() }.start()
            } else { alpha = 1f; panel.scaleX = 1f; panel.scaleY = 1f; panel.translationY = 0f }
        }
        // switching between menus: a soft cross-fade of the content
        body.alpha = 0f; body.animate().alpha(1f).setDuration(220).setInterpolator(ease).start()
    }

    private fun limitHeight() {
        val maxH = (resources.displayMetrics.heightPixels * 0.72f).toInt()
        scroll.layoutParams = scroll.layoutParams.apply { height = LinearLayout.LayoutParams.WRAP_CONTENT }
        scroll.post {
            if (scroll.height > maxH) scroll.layoutParams = scroll.layoutParams.apply { height = maxH }
        }
    }

    /** List of choices; [keepOpen] = picking a row does not close the dialog (settings toggles). */
    fun menu(title: String, items: List<String>, focus: Int = 0, keepOpen: Boolean = false, pick: (Int) -> Unit) {
        open(title, Entry(title) { f -> menu(title, items, f, keepOpen, pick) }); place(false)
        items.forEachIndexed { i, label ->
            val row = Tile(context, Tile.Kind.BAR, S).apply { frost = true;
                this.title = label; icon = null
                setOnClickListener { if (!keepOpen) close(false); pick(i) }
            }
            body.addView(row, LinearLayout.LayoutParams(-1, d(64)).apply { if (i > 0) topMargin = d(12) })
        }
        limitHeight()
        val f = focus.coerceIn(0, maxOf(0, items.size - 1))
        body.post { body.getChildAt(f)?.let { it.requestFocus(); scroll.scrollTo(0, maxOf(0, it.top - d(120))) } }
    }

    /** One-line text input with OK / Cancel. */
    fun input(title: String, hint: String, initial: String, okLabel: String, cancelLabel: String, uri: Boolean = false, ok: (String) -> Unit) {
        open(title, Entry(title) { _ -> input(title, hint, initial, okLabel, cancelLabel, uri, ok) }); place(true)
        val et = EditText(context).apply {
            setSingleLine(); this.hint = hint; setText(initial); setSelection(text.length)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 28 * S); setTextColor(Color.WHITE); setHintTextColor(0x80FFFFFF.toInt())
            inputType = InputType.TYPE_CLASS_TEXT or (if (uri) InputType.TYPE_TEXT_VARIATION_URI else InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
            imeOptions = EditorInfo.IME_ACTION_GO
            background = GradientDrawable().apply { setColor(0x22FFFFFF); setStroke(d(2), 0x55FFFFFF); cornerRadius = 32 * S }
            setPadding(d(28), 0, d(28), 0)
            setOnEditorActionListener { _, _, _ -> val t = text.toString(); close(false); ok(t); true }
        }
        body.addView(et, LinearLayout.LayoutParams(-1, d(68)))
        val btns = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END; clipChildren = false }
        val cancel = Tile(context, Tile.Kind.CHIP, S).apply { frost = true; this.title = cancelLabel; setOnClickListener { back() } }
        val okB = Tile(context, Tile.Kind.CHIP, S).apply { frost = true; this.title = okLabel; setOnClickListener { val t = et.text.toString(); close(false); ok(t) } }
        btns.addView(cancel, LinearLayout.LayoutParams(-2, d(60)))
        btns.addView(okB, LinearLayout.LayoutParams(-2, d(60)).apply { leftMargin = d(16) })
        body.addView(btns, LinearLayout.LayoutParams(-1, -2).apply { topMargin = d(22) })
        limitHeight()
        et.post {
            et.requestFocus()
            (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(et, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    /** Back: the previous menu if there is one, otherwise close. */
    fun back() {
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(windowToken, 0)
        if (stack.size > 1) {
            stack.removeAt(stack.size - 1)
            val e = stack.last()
            restoring = true
            try { e.show(e.focus) } finally { restoring = false }
        } else close()
    }

    /** [restoreFocus] = false: closed by a pick, which may open the next menu (it then stacks on this one). */
    fun close(restoreFocus: Boolean = true) {
        if (!isOpen) return
        (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(windowToken, 0)
        if (restoreFocus) {
            stack.clear(); picking = false; closing = true
            animate().cancel(); panel.animate().cancel()
            animate().alpha(0f).setDuration(200).setInterpolator(ease).withEndAction {
                if (closing) { closing = false; visibility = View.GONE; body.removeAllViews() }
            }.start()
            panel.animate().scaleX(0.96f).scaleY(0.96f).setDuration(200).setInterpolator(ease).start()
            onClosed?.invoke()   // first: it lets the screen behind take focus again
            returnFocus?.takeIf { it.isAttachedToWindow }?.requestFocus(); returnFocus = null
            return
        }
        stack.lastOrNull()?.focus = focusedRow()
        picking = true
        visibility = View.GONE
        body.removeAllViews()
        // two posts: a pick that opens its next menu through ui.post still counts as "opened from this menu"
        post { post {
            if (picking && !isOpen) {
                picking = false; stack.clear()
                onClosed?.invoke()
                returnFocus?.takeIf { it.isAttachedToWindow }?.requestFocus(); returnFocus = null
            }
        } }
    }

    fun onKey(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_BACK || e.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (e.action == KeyEvent.ACTION_UP) back()
            return true
        }
        if (e.keyCode == KeyEvent.KEYCODE_MENU) return true
        return false
    }
}

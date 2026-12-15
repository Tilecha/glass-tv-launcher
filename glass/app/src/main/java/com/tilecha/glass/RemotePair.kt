package com.tilecha.glass

import android.app.Activity
import android.os.Bundle
import android.view.KeyEvent
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout

/** Pairing a phone: the QR code (page + this TV's key) and how to use it. Non-exported. */
class RemotePairActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val S = GlassUi.scale(this)
        fun d(v: Number) = (v.toFloat() * S).toInt()
        val p = getSharedPreferences("glass", MODE_PRIVATE)
        fun L(ru: String, uk: String) = when (p.getString("lang", "ru")) { "uk" -> uk; "en" -> En.t(ru); else -> ru }
        val root = GlassUi.root(this)
        val panel = GlassUi.panel(this, S, 0xFF8FB4FF.toInt())
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(d(56), d(56), d(56), d(56)) }
        val qr = ImageView(this).apply { setImageBitmap(Remote.qr(Remote.pairLink(this@RemotePairActivity), d(520))); setPadding(d(18), d(18), d(18), d(18)); setBackgroundColor(android.graphics.Color.WHITE) }
        row.addView(qr, LinearLayout.LayoutParams(d(560), d(560)))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(GlassUi.text(this, S, 52, bold = true).apply { text = L("Управление с телефона", "Керування з телефона") })
        col.addView(GlassUi.text(this, S, 27, 0xDDFFFFFF.toInt()).apply {
            setLineSpacing(0f, 1.35f)
            text = L("1. Открой в Telegram бота @glass_tv_remote_bot и нажми «Открыть» (или просто наведи камеру телефона на код).\n" +
                "2. Нажми «Добавить телевизор» и отсканируй этот код.\n" +
                "3. Готово: проси ИИ, листай пультом, открывай приложения. Можно подключить несколько телевизоров.\n\n" +
                "Код — это ключ: показывай его только своим. «Новый ключ» в настройках отключит все телефоны.\n" +
                "Телевизор: " + Remote.tvName(this@RemotePairActivity),
                "1. Відкрий у Telegram бота @glass_tv_remote_bot і натисни «Відкрити» (або просто наведи камеру телефона на код).\n" +
                "2. Натисни «Додати телевізор» і відскануй цей код.\n" +
                "3. Готово: проси ШІ, гортай пультом, відкривай застосунки. Можна підключити кілька телевізорів.\n\n" +
                "Код — це ключ: показуй його лише своїм. «Новий ключ» у налаштуваннях відключить усі телефони.\n" +
                "Телевізор: " + Remote.tvName(this@RemotePairActivity))
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = d(24) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = d(56) })
        panel.addView(row, FrameLayout.LayoutParams(-1, -2))
        root.addView(panel, FrameLayout.LayoutParams(d(1600), d(680)).apply { leftMargin = d(160); topMargin = d(200) })
        setContentView(root)
        Remote.start(this)
    }
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean { if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) { finish(); return true }; return super.onKeyDown(keyCode, event) }
}

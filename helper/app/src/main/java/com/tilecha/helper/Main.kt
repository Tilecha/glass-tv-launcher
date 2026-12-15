package com.tilecha.helper

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class Main : Activity() {
    private lateinit var log: TextView

    private fun say(s: String) { log.append(s + "\n") }

    // Пробує запустити службу кількома способами, пише результат
    private fun svc(pkg: String, cls: String, extras: Map<String, String>) {
        val i = Intent().setComponent(ComponentName(pkg, cls))
        extras.forEach { (k, v) -> i.putExtra(k, v) }
        try { say("startService $cls -> " + startService(i)) }
        catch (e: Throwable) { say("startService ERR: ${e.javaClass.simpleName}: ${e.message}") }
        try { say("startForegroundService -> " + startForegroundService(i)) }
        catch (e: Throwable) { say("startForegroundService ERR: ${e.javaClass.simpleName}: ${e.message}") }
    }

    private fun act(i: Intent, name: String) {
        try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); say("$name: opened") }
        catch (e: Throwable) { say("$name ERR: ${e.javaClass.simpleName}: ${e.message}") }
    }

    private fun facMenu(cmd: String) = svc("com.cvte.fac.menu", "com.cvte.fac.menu.app.TvMenuWindowManagerService",
        mapOf("com.cvte.fac.menu.commmand" to "com.cvte.fac.menu.commmand.$cmd"))

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 30, 40, 30); setBackgroundColor(Color.rgb(20, 24, 32)) }
        fun btn(t: String, f: () -> Unit) = Button(this).apply { text = t; textSize = 20f; setOnClickListener { f() } }.also { root.addView(it) }
        btn("1. Factory menu (F1 / Enter)") { facMenu("factory_menu") }
        btn("2. Service menu (license.at)") { svc("com.cvte.license.at", "com.cvte.license.at.job.MainWindowManagerService", mapOf("START_MODE" to "SERVICE_MENU_MODE")) }
        btn("3. Wi-Fi settings") { act(Intent().setComponent(ComponentName("com.cvte.settings", "com.cvte.settings.net.wifi.activity.WiFiActivity")), "WiFiActivity") }
        btn("4. Network settings") { act(Intent().setComponent(ComponentName("com.cvte.settings", "com.cvte.settings.Settings\$NetworkSettings")), "NetworkSettings") }
        btn("5. Android Wi-Fi panel") { act(Intent("android.settings.WIFI_SETTINGS"), "WIFI_SETTINGS") }
        btn("6. TV settings / source") { act(Intent().setComponent(ComponentName("com.cvte.tv.setting", "com.cvte.tv.setting.TvSettingActivity")), "TvSetting") }
        log = TextView(this).apply { textSize = 16f; setTextColor(Color.WHITE) }
        root.addView(log)
        setContentView(ScrollView(this).apply { addView(root) })
        say("F1 = factory menu, F2 = service menu")
    }

    // Клавіші-ярлики для клавіатури
    override fun onKeyDown(code: Int, e: KeyEvent?): Boolean {
        when (code) {
            KeyEvent.KEYCODE_F1 -> { facMenu("factory_menu"); return true }
            KeyEvent.KEYCODE_F2 -> { svc("com.cvte.license.at", "com.cvte.license.at.job.MainWindowManagerService", mapOf("START_MODE" to "SERVICE_MENU_MODE")); return true }
        }
        return super.onKeyDown(code, e)
    }
}

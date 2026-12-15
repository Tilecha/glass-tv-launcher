package com.tilecha.glass

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Socket
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

/**
 * HTTP for downloads and updates that also works on TV boxes with a broken network setup:
 * when the box's DNS does not resolve a name, the address comes from DNS-over-HTTPS at a fixed IP (Cloudflare, Google)
 * and the connection goes to that IP with the real name for TLS (SNI) and certificate checking, so nothing is weakened.
 * [explain] turns the usual failures into words (no DNS, wrong date on the device).
 */
object Net {
    private val cache = HashMap<String, Pair<String, Long>>()

    /** A connection to [url] (redirects are not followed). */
    fun open(url: String, connectMs: Int = 12000, readMs: Int = 20000): HttpURLConnection {
        val u = URL(url)
        val direct = try { InetAddress.getAllByName(u.host); true } catch (e: UnknownHostException) { false }
        val c = if (direct || u.protocol != "https") u.openConnection() as HttpURLConnection else {
            val ip = resolve(u.host) ?: throw UnknownHostException(u.host)
            viaIp(u, ip)
        }
        c.connectTimeout = connectMs; c.readTimeout = readMs; c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", "Glass")
        return c
    }

    /** Follows redirects (GitHub sends files from its storage host). */
    fun follow(url: String, connectMs: Int = 12000, readMs: Int = 20000): HttpURLConnection {
        var u = url
        repeat(7) {
            val c = open(u, connectMs, readMs)
            if (c.responseCode in 300..399) { u = URL(URL(u), c.getHeaderField("Location")).toString(); c.disconnect(); return@repeat }
            return c
        }
        throw java.io.IOException("too many redirects")
    }

    /** IPv4 address of [host] over DNS-over-HTTPS, asked at fixed IPs (no DNS needed for that). */
    fun resolve(host: String): String? {
        synchronized(cache) { cache[host]?.let { if (System.currentTimeMillis() < it.second) return it.first } }
        for (q in listOf("https://1.1.1.1/dns-query?name=$host&type=A", "https://8.8.8.8/resolve?name=$host&type=A", "https://1.0.0.1/dns-query?name=$host&type=A")) try {
            val c = URL(q).openConnection() as HttpURLConnection
            c.connectTimeout = 6000; c.readTimeout = 6000; c.setRequestProperty("Accept", "application/dns-json")
            val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val a = j.optJSONArray("Answer") ?: continue
            for (i in 0 until a.length()) {
                val r = a.getJSONObject(i)
                if (r.optInt("type") == 1) {
                    val ip = r.optString("data")
                    synchronized(cache) { cache[host] = ip to System.currentTimeMillis() + r.optLong("TTL", 300).coerceIn(60, 3600) * 1000 }
                    android.util.Log.i("Glass", "net: $host -> $ip over DNS-over-HTTPS")
                    return ip
                }
            }
        } catch (e: Exception) { }
        return null
    }

    private fun viaIp(u: URL, ip: String): HttpURLConnection {
        val c = URL(u.protocol, ip, u.port, u.file).openConnection() as HttpsURLConnection
        c.setRequestProperty("Host", u.host)
        c.sslSocketFactory = SniFactory(HttpsURLConnection.getDefaultSSLSocketFactory(), u.host)
        c.hostnameVerifier = HostnameVerifier { _, s -> HttpsURLConnection.getDefaultHostnameVerifier().verify(u.host, s) }
        return c
    }

    /** Sends the real host name in TLS (SNI) while the socket goes to an IP. */
    private class SniFactory(val d: SSLSocketFactory, val host: String) : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = d.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = d.supportedCipherSuites
        override fun createSocket(s: Socket, h: String?, p: Int, auto: Boolean): Socket = d.createSocket(s, host, p, auto)
        override fun createSocket(h: String?, p: Int): Socket = d.createSocket(host, p)
        override fun createSocket(h: String?, p: Int, la: InetAddress?, lp: Int): Socket = d.createSocket(host, p, la, lp)
        override fun createSocket(a: InetAddress?, p: Int): Socket = d.createSocket(a, p)
        override fun createSocket(a: InetAddress?, p: Int, la: InetAddress?, lp: Int): Socket = d.createSocket(a, p, la, lp)
    }

    /** True when the device clock is clearly wrong (boxes without a clock battery start in the past): TLS then fails. */
    fun clockWrong(): Boolean = System.currentTimeMillis() < 1735689600000L   // before 2025-01-01

    /** The reason of a network failure, in words. */
    fun explain(e: Throwable?): String {
        if (clockWrong()) return AiSession.L("неверная дата на устройстве (${java.text.SimpleDateFormat("dd.MM.yyyy").format(java.util.Date())}): поставь дату и время в настройках",
            "невірна дата на пристрої (${java.text.SimpleDateFormat("dd.MM.yyyy").format(java.util.Date())}): встанови дату і час у налаштуваннях")
        var x = e
        while (x != null) {
            when (x) {
                is UnknownHostException -> return AiSession.L("адрес сайта не находится (DNS): проверь интернет на устройстве", "адреса сайту не знаходиться (DNS): перевір інтернет на пристрої")
                is java.security.cert.CertificateExpiredException, is java.security.cert.CertificateNotYetValidException ->
                    return AiSession.L("неверная дата или время на устройстве", "невірна дата або час на пристрої")
                is javax.net.ssl.SSLException -> return AiSession.L("защищённое соединение не удалось (дата/время или старая система): ", "захищене з'єднання не вдалося (дата/час або стара система): ") + (x.message ?: "").take(80)
                is java.net.SocketTimeoutException, is java.net.ConnectException -> return AiSession.L("сервер не отвечает: проверь интернет", "сервер не відповідає: перевір інтернет")
            }
            x = x.cause
        }
        return e?.message?.take(100) ?: AiSession.L("нет связи", "немає зв'язку")
    }
}

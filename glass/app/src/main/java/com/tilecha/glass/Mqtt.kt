package com.tilecha.glass

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.security.SecureRandom
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

/**
 * A minimal MQTT 3.1.1 client (TLS, QoS 0): connect, subscribe to one topic, publish to it.
 * Public brokers carry the phone <-> TV messages without a daily quota (ntfy.sh allows ~250 a day per network).
 * The messages are AES-GCM sealed by Remote before they get here, so the broker sees only noise.
 */
class Mqtt(private val host: String, private val port: Int, private val topic: String, private val onMessage: (String) -> Unit) {
    @Volatile private var alive = true
    @Volatile private var out: OutputStream? = null
    @Volatile private var sock: SSLSocket? = null
    val connected get() = out != null

    fun start(): Mqtt {
        thread(name = "mqtt-$host") {
            while (alive) {
                try { session() } catch (e: Exception) { android.util.Log.i("Glass", "mqtt $host: ${e.message}") }
                out = null; try { sock?.close() } catch (e: Exception) { }
                if (alive) try { Thread.sleep(5000) } catch (e: InterruptedException) { }
            }
        }
        return this
    }
    fun stop() { alive = false; out = null; try { sock?.close() } catch (e: Exception) { } }

    fun publish(payload: String): Boolean {
        val o = out ?: return false
        return try { synchronized(o) { packet(o, 0x30, str(topic) + payload.toByteArray()) }; true } catch (e: Exception) { false }
    }

    private fun session() {
        val s = SSLSocketFactory.getDefault().createSocket() as SSLSocket
        sock = s
        s.connect(InetSocketAddress(host, port), 15000)
        s.startHandshake()
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, s.session)) throw java.io.IOException("certificate does not match $host")
        s.soTimeout = 90_000
        val o = BufferedOutputStream(s.outputStream)
        val i = DataInputStream(BufferedInputStream(s.inputStream))
        val cid = "glass-tv-" + ByteArray(6).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        // CONNECT: protocol "MQTT" level 4, clean session, keep-alive 60 s
        packet(o, 0x10, str("MQTT") + byteArrayOf(4, 2, 0, 60) + str(cid))
        val (h, body) = read(i)
        if (h shr 4 != 2 || body.size < 2 || body[1].toInt() != 0) throw java.io.IOException("connect refused")
        packet(o, 0x82, byteArrayOf(0, 1) + str(topic) + byteArrayOf(0))   // SUBSCRIBE, QoS 0
        out = o
        android.util.Log.i("Glass", "mqtt $host: connected")
        thread(name = "mqtt-ping") {
            while (out === o) {
                try { Thread.sleep(30_000) } catch (e: InterruptedException) { }
                if (out !== o) break
                try { synchronized(o) { o.write(0xC0); o.write(0); o.flush() } } catch (e: Exception) { break }
            }
        }
        while (alive) {
            val (hh, b) = read(i)
            if (hh shr 4 != 3) continue   // only PUBLISH matters (SUBACK, PINGRESP are skipped)
            val tl = ((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)
            var p = 2 + tl
            if ((hh shr 1) and 3 > 0) p += 2   // a packet id with QoS 1/2
            if (p <= b.size) try { onMessage(String(b, p, b.size - p)) } catch (e: Exception) { }
        }
    }

    private fun str(s: String): ByteArray { val b = s.toByteArray(); return byteArrayOf((b.size shr 8).toByte(), b.size.toByte()) + b }
    private fun packet(o: OutputStream, type: Int, body: ByteArray) {
        val h = ByteArrayOutputStream(); h.write(type)
        var n = body.size
        do { var d = n % 128; n /= 128; if (n > 0) d = d or 0x80; h.write(d) } while (n > 0)
        o.write(h.toByteArray()); o.write(body); o.flush()
    }
    private fun read(i: DataInputStream): Pair<Int, ByteArray> {
        val h = i.readUnsignedByte()
        var len = 0; var mul = 1
        while (true) { val d = i.readUnsignedByte(); len += (d and 0x7F) * mul; if (d and 0x80 == 0) break; mul *= 128; if (mul > 128 * 128 * 128) throw java.io.IOException("bad length") }
        if (len > 4_000_000) throw java.io.IOException("too big")
        val b = ByteArray(len); i.readFully(b)
        return h to b
    }
}

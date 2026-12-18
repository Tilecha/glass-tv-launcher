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
/**
 * Freshness of sealed messages when the device clock may be wrong: a message is fresh if its time is near ours, or not
 * older than the newest message already accepted (that one was authentic: only the key holder can seal). A box with a
 * wrong clock then still works, and an old message replayed later is refused.
 */
object Fresh {
    @Volatile var lastDrop = ""
    fun ok(ctx: android.content.Context, key: String, ts: Long, window: Long): Boolean {
        val p = ctx.getSharedPreferences("glass", android.content.Context.MODE_PRIVATE)
        val now = System.currentTimeMillis(); val max = p.getLong("fresh_$key", 0)
        val good = Math.abs(now - ts) <= window || (max > 0 && ts >= max - window) || Net.clockWrong()
        if (good) { if (ts > max) p.edit().putLong("fresh_$key", ts).apply() }
        else lastDrop = "время расходится на ${(now - ts) / 60000} мин"
        return good
    }
}

class Mqtt(private val host: String, private val port: Int, private val topic: String, private val user: String? = null, private val onMessage: (String) -> Unit) {
    companion object {
        /** Pause between pings, for all links: 8 s, and 2 s for good once a link went silent on this network. */
        @Volatile private var pingMs = 8_000L
    }
    @Volatile private var alive = true
    @Volatile private var out: OutputStream? = null
    @Volatile private var sock: java.net.Socket? = null
    val connected get() = out != null
    val name get() = host.substringBefore('.').let { if (it == "broker" || it == "public") host.split('.')[1] else it }
    @Volatile var lastError = ""
    @Volatile var received = 0
    @Volatile var packets = 0
    @Volatile var sessions = 0
    @Volatile var lastEnd = ""
    @Volatile var lastIn = 0L
    @Volatile var onConnect: ((Mqtt) -> Unit)? = null

    fun start(): Mqtt {
        thread(name = "mqtt-$host") {
            while (alive) {
                try { sessions++; session(); lastEnd = lastError } catch (e: Exception) { lastEnd = e.toString().take(80); lastError = (e.message ?: e.javaClass.simpleName).take(60); android.util.Log.i("Glass", "mqtt $host: ${e.message}") }
                out = null; try { sock?.close() } catch (e: Exception) { }
                if (alive) try { Thread.sleep(if (lastError == "тишина") 500 else 5000) } catch (e: InterruptedException) { }
            }
        }
        return this
    }
    fun stop() { alive = false; out = null; try { sock?.close() } catch (e: Exception) { } }

    /** Packets to send: written by the one I/O thread between reads (Android 7 TLS stalled reading for good
     *  once another thread wrote to the socket while a read was waiting). */
    private val outQ = java.util.concurrent.LinkedBlockingQueue<Pair<Int, ByteArray>>()
    fun publish(payload: String): Boolean {
        if (out == null) return false
        outQ.add(0x30 to (str(topic) + payload.toByteArray())); return true
    }

    private fun session() {
        // the address: the system DNS with a time limit, else DNS-over-HTTPS (TV boxes with a broken DNS hung here for minutes)
        lastError = "DNS…"
        val ip = resolve(host) ?: throw java.io.IOException("DNS: $host")
        lastError = "connect…"
        val o: OutputStream; val i: DataInputStream; val s: java.net.Socket
        if (android.os.Build.VERSION.SDK_INT < 26) {
            // Android 7 and older: TLS sockets there ignore the read timeout and go deaf once written to while a read waits
            // (verified on an Android 7 box: connected, then nothing more ever arrived). Plain MQTT on 1883 instead: every
            // message is already sealed end to end (AES-GCM with the pairing key, freshness and id checks), so TLS adds no secrecy here.
            s = java.net.Socket(); sock = s
            s.connect(InetSocketAddress(ip, 1883), 15000); s.soTimeout = 20000
            o = BufferedOutputStream(s.outputStream); i = DataInputStream(BufferedInputStream(s.inputStream))
        } else {
            val t = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket() as SSLSocket
            try { t.sslParameters = t.sslParameters.apply { serverNames = listOf(javax.net.ssl.SNIHostName(host)) } } catch (e: Exception) { }
            s = t; sock = t
            t.connect(InetSocketAddress(ip, port), 15000); t.soTimeout = 20000
            lastError = "TLS…"
            t.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, t.session)) throw java.io.IOException("certificate does not match $host")
            if (port == 443) {
                // MQTT over a WebSocket on the HTTPS port: networks that block 8883 still let this through
                val ws = WebSocket(t, host); o = ws.out; i = DataInputStream(ws.inp)
            } else { o = BufferedOutputStream(t.outputStream); i = DataInputStream(BufferedInputStream(t.inputStream)) }
        }
        lastError = ""
        val cid = "glass-tv-" + ByteArray(6).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        // CONNECT: protocol "MQTT" level 4, clean session, keep-alive 60 s (+ user and password where the broker wants them)
        if (user == null) packet(o, 0x10, str("MQTT") + byteArrayOf(4, 2, 0, 60) + str(cid))
        else packet(o, 0x10, str("MQTT") + byteArrayOf(4, 0xC2.toByte(), 0, 60) + str(cid) + str(user) + str(user))
        val (h, body) = read(i)
        if (h shr 4 != 2 || body.size < 2 || body[1].toInt() != 0) throw java.io.IOException("connect refused")
        packet(o, 0x82, byteArrayOf(0, 1) + str(topic) + byteArrayOf(0))   // SUBSCRIBE, QoS 0
        // SUBACK: a refused subscription (0x80) looked "connected" but never got anything
        val (sh, sb) = read(i)
        if (sh shr 4 == 9 && sb.size >= 3 && (sb[2].toInt() and 0xFF) == 0x80) throw java.io.IOException("subscribe refused")
        lastIn = System.currentTimeMillis()
        out = o
        android.util.Log.i("Glass", "mqtt $host: connected")
        outQ.clear()
        try { onConnect?.invoke(this) } catch (e: Exception) { }
        var lastPing = System.currentTimeMillis()
        while (alive) {
            // send what is waiting, then wait for the next packet in short steps (only this thread touches the socket)
            while (true) { val (t, body) = outQ.poll() ?: break; packet(o, t, body) }
            val now = System.currentTimeMillis()
            // some networks forget a connection after under 5 s of quiet (measured on a TV box: answers after 3 s pauses, none after 5 s)
            if (now - lastPing >= pingMs) { o.write(byteArrayOf(0xC0.toByte(), 0)); o.flush(); lastPing = now }
            // every ping gets an answer: nothing at all for that long = a silently dead link, start over
            if (now - lastIn > pingMs * 2 + 4_000) { pingMs = 2_000; lastError = "тишина"; android.util.Log.i("Glass", "mqtt $host: silent, reconnect"); return }
            s.soTimeout = 300
            val first = try { i.readUnsignedByte() } catch (e: java.net.SocketTimeoutException) { continue }
            s.soTimeout = 20_000
            val (hh, b) = read(i, first)
            packets++; lastIn = System.currentTimeMillis()
            if (hh shr 4 != 3) continue   // only PUBLISH matters (SUBACK, PINGRESP are skipped)
            val tl = ((b[0].toInt() and 0xFF) shl 8) or (b[1].toInt() and 0xFF)
            var p = 2 + tl
            if ((hh shr 1) and 3 > 0) p += 2   // a packet id with QoS 1/2
            if (p <= b.size) received++
            // handled off the reading thread: a slow handler must never stop the link from reading
            if (p <= b.size) { val msg = String(b, p, b.size - p); thread(name = "mqtt-msg") { try { onMessage(msg) } catch (e: Throwable) { } } }
        }
    }

    private fun resolve(h: String): java.net.InetAddress? {
        val q = java.util.concurrent.LinkedBlockingQueue<Any>()
        thread(isDaemon = true) { try { q.add(java.net.InetAddress.getByName(h)) } catch (e: Exception) { q.add(e) } }
        val r = q.poll(6, java.util.concurrent.TimeUnit.SECONDS)
        if (r is java.net.InetAddress) return r
        return Net.resolve(h)?.let { java.net.InetAddress.getByName(it) }
    }

    private fun str(s: String): ByteArray { val b = s.toByteArray(); return byteArrayOf((b.size shr 8).toByte(), b.size.toByte()) + b }
    private fun packet(o: OutputStream, type: Int, body: ByteArray) {
        val h = ByteArrayOutputStream(); h.write(type)
        var n = body.size
        do { var d = n % 128; n /= 128; if (n > 0) d = d or 0x80; h.write(d) } while (n > 0)
        o.write(h.toByteArray()); o.write(body); o.flush()
    }
    private fun read(i: DataInputStream, first: Int = -1): Pair<Int, ByteArray> {
        val h = if (first >= 0) first else i.readUnsignedByte()
        var len = 0; var mul = 1
        while (true) { val d = i.readUnsignedByte(); len += (d and 0x7F) * mul; if (d and 0x80 == 0) break; mul *= 128; if (mul > 128 * 128 * 128) throw java.io.IOException("bad length") }
        if (len > 4_000_000) throw java.io.IOException("too big")
        val b = ByteArray(len); i.readFully(b)
        return h to b
    }
}

/** A client WebSocket (RFC 6455) over an open TLS socket: binary frames, masked as clients must; ping is answered. */
private class WebSocket(s: SSLSocket, host: String) {
    private val raw = BufferedOutputStream(s.outputStream)
    private val rin = DataInputStream(BufferedInputStream(s.inputStream))
    init {
        val key = android.util.Base64.encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) }, android.util.Base64.NO_WRAP)
        raw.write(("GET /mqtt HTTP/1.1\r\nHost: $host\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: $key\r\n" +
            "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Protocol: mqtt\r\n\r\n").toByteArray()); raw.flush()
        val status = line(); if (!status.contains(" 101")) throw java.io.IOException("websocket: $status")
        while (line().isNotEmpty()) { }
    }
    private fun line(): String { val b = ByteArrayOutputStream(); while (true) { val c = rin.read(); if (c < 0) throw java.io.EOFException(); if (c == '\n'.code) break; if (c != '\r'.code) b.write(c) }; return b.toString() }
    private fun frame(op: Int, data: ByteArray, off: Int = 0, len: Int = data.size) = synchronized(raw) {
        raw.write(0x80 or op)
        when { len < 126 -> raw.write(0x80 or len); len < 65536 -> { raw.write(0x80 or 126); raw.write(len shr 8); raw.write(len and 255) }
            else -> { raw.write(0x80 or 127); for (k in 7 downTo 0) raw.write(((len.toLong() shr (8 * k)) and 255).toInt()) } }
        val m = ByteArray(4).also { SecureRandom().nextBytes(it) }; raw.write(m)
        val x = ByteArray(len) { (data[off + it].toInt() xor m[it and 3].toInt()).toByte() }; raw.write(x); raw.flush()
    }
    /** Collects one MQTT packet and sends it as one frame on flush. */
    val out = object : OutputStream() {
        private val buf = ByteArrayOutputStream()
        override fun write(b: Int) { buf.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { buf.write(b, off, len) }
        override fun flush() { if (buf.size() > 0) { frame(2, buf.toByteArray()); buf.reset() } }
    }
    val inp = object : java.io.InputStream() {
        private var cur = ByteArray(0); private var pos = 0
        private fun fill(): Boolean {
            while (pos >= cur.size) {
                val b0 = rin.readUnsignedByte(); val b1 = rin.readUnsignedByte()
                var len = (b1 and 0x7F).toLong()
                if (len == 126L) len = rin.readUnsignedShort().toLong() else if (len == 127L) len = rin.readLong()
                if (len > 4_000_000) throw java.io.IOException("frame too big")
                val mask = if (b1 and 0x80 != 0) ByteArray(4).also { rin.readFully(it) } else null
                val d = ByteArray(len.toInt()); rin.readFully(d); if (mask != null) for (k in d.indices) d[k] = (d[k].toInt() xor mask[k and 3].toInt()).toByte()
                when (b0 and 0x0F) { 8 -> return false; 9 -> frame(10, d); 0, 1, 2 -> { cur = d; pos = 0 } }
            }
            return true
        }
        override fun read(): Int = if (!fill()) -1 else cur[pos++].toInt() and 0xFF
        override fun read(b: ByteArray, off: Int, len: Int): Int { if (len == 0) return 0; if (!fill()) return -1; val n = minOf(len, cur.size - pos); System.arraycopy(cur, pos, b, off, n); pos += n; return n }
    }
}

package com.tilecha.glass

import android.content.Context
import dadb.AdbKeyPair
import dadb.Dadb
import java.io.File

/**
 * Shell rights for the launcher: it talks to the TV's own adbd over localhost (adb over TCP is on, port 5555).
 * Used for what an app can't do itself: remote key presses for the assistant, the system dark/light mode.
 * Call from a worker thread.
 */
object Shell {
    @Volatile private var conn: Dadb? = null

    /** No adbd on this device (TV boxes): do not knock again for a minute, every caller would wait for the refusal. */
    @Volatile private var downUntil = 0L
    @Synchronized fun run(ctx: Context, cmd: String): String? {
        if (System.currentTimeMillis() < downUntil) return null
        repeat(2) {
            try {
                val d = conn ?: opened(ctx) ?: return null
                // streaming an APK from a stick is slow; anything else answers in seconds or never
                return limited(if ("install" in cmd) 300 else 30) { d.shell(cmd).allOutput }
            } catch (e: java.util.concurrent.TimeoutException) { hung(cmd); return null
            } catch (e: Throwable) {
                if (generateSequence(e) { it.cause }.any { it is java.net.ConnectException }) { downUntil = System.currentTimeMillis() + 60_000; return null }
                android.util.Log.w("Glass", "shell: $cmd", e)
                try { conn?.close() } catch (x: Throwable) { }
                conn = null
            }
        }
        return null
    }

    /** Runs [f] on its own thread for at most [sec] seconds: a half-dead link never answers and never fails, and everybody else waits for the lock. */
    private fun <T> limited(sec: Long, f: () -> T): T {
        val t = java.util.concurrent.FutureTask(f)
        kotlin.concurrent.thread(isDaemon = true, name = "adb-cmd") { t.run() }
        try { return t.get(sec, java.util.concurrent.TimeUnit.SECONDS) } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
    }
    /** The link stopped answering: drop it and leave it alone for 10 minutes, the callers go their way without adb. */
    private fun hung(what: String) {
        android.util.Log.w("Glass", "shell: link hangs on ${what.take(60)}")
        val c = conn; conn = null; downUntil = System.currentTimeMillis() + 600_000
        kotlin.concurrent.thread(isDaemon = true) { try { c?.close() } catch (x: Throwable) { } }
    }

    /** A new link, or null within 6 s. Some boxes accept the connection and never answer: without the limit every caller waited behind that one for good. */
    private fun opened(ctx: Context): Dadb? {
        val q = java.util.concurrent.LinkedBlockingQueue<Any>()
        kotlin.concurrent.thread(isDaemon = true, name = "adb-open") {
            try { val d = Dadb.create("127.0.0.1", 5555, keys(ctx)); d.shell("echo ok"); q.add(d) } catch (e: Throwable) { q.add(e) }
        }
        val r = q.poll(6, java.util.concurrent.TimeUnit.SECONDS)
        if (r is Dadb) { conn = r; return r }
        downUntil = System.currentTimeMillis() + if (r == null) 600_000 else 60_000
        return null
    }

    private fun keys(ctx: Context): AdbKeyPair {
        val priv = File(ctx.filesDir, "adbkey"); val pub = File(ctx.filesDir, "adbkey.pub")
        if (!priv.exists() || !pub.exists()) AdbKeyPair.generate(priv, pub)
        return AdbKeyPair.read(priv, pub)
    }

    /**
     * Root shell for the installer's boot screen step: on userdebug firmware (CVTE) adbd can restart itself as root
     * ("adb root"). Returns true when the link runs as uid 0. Drops the other adb links for a moment (they reconnect).
     */
    fun root(ctx: Context): Boolean {
        if (run(ctx, "id")?.contains("uid=0") == true) return true
        if (run(ctx, "getprop ro.debuggable")?.trim() != "1") return false
        try {
            synchronized(this) {
                val d = conn ?: Dadb.create("127.0.0.1", 5555, keys(ctx))
                try { d.open("root:").use { s -> s.source.readUtf8Line() } } catch (e: Throwable) { }
                try { d.close() } catch (e: Throwable) { }
                conn = null
            }
        } catch (e: Throwable) { return false }
        repeat(10) { Thread.sleep(1000); if (run(ctx, "id")?.contains("uid=0") == true) return true }
        return false
    }

    fun key(ctx: Context, code: Int) = run(ctx, "input keyevent $code") != null

    /** Installs an APK file of ours (pushed over the adb link, then pm install). Returns null on success, else the error. */
    fun available(ctx: Context) = run(ctx, "echo ok")?.contains("ok") == true
    /** Like [available], but never waits longer than [ms]: on some boxes the local adb link hangs (auth pending, half-open port). */
    fun availableWithin(ctx: Context, ms: Long): Boolean {
        val q = java.util.concurrent.LinkedBlockingQueue<Boolean>()
        kotlin.concurrent.thread(isDaemon = true) { q.add(try { available(ctx) } catch (e: Throwable) { false }) }
        return q.poll(ms, java.util.concurrent.TimeUnit.MILLISECONDS) ?: false.also { android.util.Log.i("Glass", "shell: no answer in $ms ms") }
    }

    @Synchronized fun install(ctx: Context, f: File): String? {
        repeat(2) {
            try {
                val d = conn ?: opened(ctx) ?: return "no adb link"
                limited(120) { d.install(f, "-r", "-g") }; return null
            } catch (e: java.util.concurrent.TimeoutException) { hung("install ${f.name}"); return "no adb link"
            } catch (e: Throwable) {
                android.util.Log.w("Glass", "install ${f.name}", e)
                if (e.message?.contains("INSTALL_") == true) return e.message
                try { conn?.close() } catch (x: Throwable) { }
                conn = null
            }
        }
        return "no adb link"
    }

    /**
     * The remote's mic key straight from the kernel (getevent over our own adb link): the firmware hides it from apps
     * and reports only its release, but hold-to-talk needs the press too. KEY_VOICECOMMAND = 0x246.
     * Runs for the life of the process, reconnecting if the link drops.
     */
    fun watchMicKey(ctx: Context, onKey: (down: Boolean) -> Unit) {
        Thread({
            var fails = 0
            while (true) {
                try {
                    Dadb.create("127.0.0.1", 5555, keys(ctx)).use { d ->
                        // pty: without a terminal getevent buffers its output and the press would arrive only with later events
                        d.open("shell,pty:getevent").use { s ->
                            while (true) {
                                val ln = s.source.readUtf8Line() ?: break
                                val p = ln.substringAfter(": ", ln).trim().split(Regex("\\s+"))
                                // KEY_VOICECOMMAND (0x246) or KEY_ASSISTANT (0x247): the mic key of most voice remotes
                                if (p.size == 3 && p[0] == "0001" && (p[1] == "0246" || p[1] == "0247")) { val v = p[2].trim().toLongOrNull(16) ?: continue; if (v <= 1) { android.util.Log.i("GlassAI", "mic key " + (if (v == 1L) "down" else "up")); onKey(v == 1L) } }
                            }
                        }
                    }
                    fails = 0
                } catch (e: Throwable) { if (fails < 3) android.util.Log.w("Glass", "mic key watch: ${e.message}"); fails++ }
                // no adbd on this device (TV boxes): knock rarely, every try costs a connection
                Thread.sleep(if (fails < 3) 5000L else 300_000L)
            }
        }, "mic-key").apply { isDaemon = true }.start()
    }
}

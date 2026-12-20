package dev.omalauncher.linux

import android.os.SystemClock
import android.util.Log
import java.io.IOException
import kotlin.concurrent.thread

private const val MAX_BACKOFF_MS = 60_000L

class GuestService(
    private val proot: Proot,
    private val name: String,
    private val script: String,
    private val installed: () -> Boolean = { true },
    private val input: (() -> ByteArray?)? = null,
    private val ended: () -> Unit = {},
    private val localized: Boolean = false,
) {
    private var wanted = false
    private var started = false
    private var process: Process? = null
    private val lock = Object()

    fun start() {
        synchronized(lock) {
            if (!installed()) return
            wanted = true
            lock.notify()
            if (started) return
            started = true
        }
        thread(name = name, isDaemon = true) { supervise() }
    }

    fun stop() = synchronized(lock) { wanted = false }

    fun restart() {
        synchronized(lock) { process }?.let(::killTree)
    }

    private fun supervise() {
        var backoff = 1000L
        while (true) {
            synchronized(lock) { while (!wanted) lock.wait() }
            val since = SystemClock.elapsedRealtime()
            val code = runCatching { runOnce() }.onFailure { Log.w(name, "can't run", it) }.getOrDefault(-1)
            ended()
            if (SystemClock.elapsedRealtime() - since > MAX_BACKOFF_MS) backoff = 1000L
            Log.w(name, "exited $code; restarting in ${backoff / 1000} s")
            Thread.sleep(backoff)
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    private fun runOnce(): Int {
        val bytes = input?.let { it() ?: throw IOException("nothing to give it") }
        val running = proot.process(script, localized = localized).start()
        synchronized(lock) { process = running }
        running.outputStream.use { out -> bytes?.let(out::write) }
        running.inputStream.bufferedReader().forEachLine { Log.i(name, it) }
        return running.waitFor().also { synchronized(lock) { process = null } }
    }
}

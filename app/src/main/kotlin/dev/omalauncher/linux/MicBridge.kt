package dev.omalauncher.linux

import android.os.Handler
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import dev.omalauncher.audio.AudioBus
import java.io.File
import java.io.FileDescriptor
import kotlin.concurrent.thread

class MicBridge(
    private val proot: Proot,
    private val bus: AudioBus,
) {
    private val fifo = File(proot.runtimeDir, FIFO)

    private val main = Handler(Looper.getMainLooper())

    private val watching = HashSet<Boolean>()

    private var open: AutoCloseable? = null

    private var stream: Listener? = null

    private interface Listener : AutoCloseable {
        fun write(
            bytes: ByteArray,
            n: Int,
        ): Boolean
    }

    private object Card : Listener {
        override fun write(
            bytes: ByteArray,
            n: Int,
        ) = true.also { SoundCard.push(bytes, n) }

        override fun close() = Unit
    }

    private class Pipe(
        private val fd: FileDescriptor,
    ) : Listener {
        private var closed = false

        @Synchronized
        override fun write(
            bytes: ByteArray,
            n: Int,
        ): Boolean {
            if (closed) return true
            try {
                Os.write(fd, bytes, 0, n)
            } catch (e: ErrnoException) {
                if (e.errno != OsConstants.EAGAIN) return false
            }
            return true
        }

        @Synchronized
        override fun close() {
            if (closed) return
            closed = true
            runCatching { Os.close(fd) }
        }
    }

    @Volatile private var wanted = false

    private val wakes = Object()

    fun start() {
        wanted = true
        synchronized(wakes) { wakes.notifyAll() }
        val card = proot.hasSoundCard
        if (watching.add(card)) thread(name = "mic-bridge", isDaemon = true) { if (card) watchCard() else watch() }
    }

    fun stop() {
        wanted = false
        main.post { listen(false) }
    }

    @WorkerThread
    private fun watchCard() {
        var on = false
        while (true) {
            on = SoundCard.recordingChanged(on)
            val now = on && wanted
            main.post { listen(now) }
        }
    }

    @WorkerThread
    private fun watch() {
        var backoff = MIN_BACKOFF_MS
        while (true) {
            synchronized(wakes) { while (!wanted) wakes.wait() }
            run {
                val began = System.currentTimeMillis()
                runCatching {
                    recheck()
                    proot.run("exec pactl subscribe") { line -> if ("source-output" in line) recheck() }
                }.onFailure { Log.w(TAG, "watching Linux's recordings failed", it) }
                main.post { listen(false) }
                if (System.currentTimeMillis() - began > MAX_BACKOFF_MS) backoff = MIN_BACKOFF_MS
            }
            Thread.sleep(backoff)
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    @WorkerThread
    private fun recheck() {
        var recordings = 0
        proot.run(COUNT) { line -> line.trim().toIntOrNull()?.let { recordings = it } }
        val on = recordings > 0 && wanted
        main.post { listen(on) }
    }

    @MainThread
    private fun listen(on: Boolean) {
        if (on && !wanted) return
        if (on == (open != null)) return
        if (!on) {
            open?.close()
            open = null
            stream = null
            Log.i(TAG, "Linux stopped recording")
            return
        }
        val out =
            try {
                if (proot.hasSoundCard) Card else Pipe(Os.open(fifo.path, OsConstants.O_WRONLY or OsConstants.O_NONBLOCK, 0))
            } catch (e: ErrnoException) {
                Log.w(TAG, "no microphone pipe yet", e)
                return
            }
        stream = out
        Log.i(TAG, "Linux is recording")
        val heard =
            bus.record({ bytes, n -> write(out, bytes, n) }) { problem ->
                Log.w(TAG, "microphone: $problem")
                if (stream === out) {
                    open = null
                    stream = null
                }
                out.close()
            }
        if (heard == null) {
            Log.w(TAG, "no microphone permission")
            stream = null
            return out.close()
        }
        open =
            AutoCloseable {
                heard.close()
                out.close()
            }
    }

    @WorkerThread
    private fun write(
        out: Listener,
        bytes: ByteArray,
        n: Int,
    ) {
        if (out.write(bytes, n)) return
        main.post {
            if (stream !== out) return@post
            Log.w(TAG, "microphone pipe closed")
            listen(false)
        }
    }

    companion object {
        const val FIFO = "mic.fifo"

        const val SOURCE = "microphone"

        private const val TAG = "mic"

        private const val MIN_BACKOFF_MS = 1000L

        private const val MAX_BACKOFF_MS = 60_000L

        private val COUNT =
            "s=\$(pactl list short sources | awk '\$2 == \"$SOURCE\" { print \$1 }'); " +
                "pactl list short source-outputs | awk -v s=\"\$s\" '\$2 == s' | wc -l"
    }
}

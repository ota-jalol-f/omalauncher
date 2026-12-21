package dev.omalauncher.audio

import android.util.Log
import androidx.annotation.WorkerThread

class EchoCanceller private constructor(
    private var handle: Long,
) : AutoCloseable {
    private val heard = FloatArray(CHUNK)
    private val played = FloatArray(CHUNK)
    private var chunks = 0

    @WorkerThread
    fun clean(
        frame: FloatArray,
        capturedAt: Long,
    ) {
        if (handle == 0L) return
        var at = 0
        while (at + CHUNK <= frame.size) {
            val chunkAt = capturedAt + at.toLong() * NANOS / SoundStation.RATE
            SoundStation.take(SoundStation.index(chunkAt + LEAD_NANOS), played)
            played(handle, played)
            System.arraycopy(frame, at, heard, 0, CHUNK)
            heard(handle, heard, (LEAD_NANOS / 1_000_000).toInt())
            System.arraycopy(heard, 0, frame, at, CHUNK)
            at += CHUNK
            if (++chunks % REPORT_CHUNKS == 0) {
                val stats = statistics(handle)
                Log.i(TAG, "delay ${stats[0]} ms, echo removed ${stats[1]} dB")
            }
        }
    }

    init {
        SoundStation.listen(true)
    }

    override fun close() {
        if (handle == 0L) return
        destroy(handle)
        handle = 0
        SoundStation.listen(false)
    }

    companion object {
        const val CHUNK = SoundStation.RATE / 100
        private const val NANOS = 1_000_000_000L
        private const val LEAD_NANOS = 40_000_000L
        private const val REPORT_CHUNKS = 500
        private const val TAG = "echo"

        private val loaded by lazy { runCatching { System.loadLibrary("echocancel") }.onFailure { Log.w(TAG, "no echo canceller", it) }.isSuccess }

        fun open(): EchoCanceller? = if (loaded) create().takeIf { it != 0L }?.let(::EchoCanceller) else null

        @JvmStatic private external fun create(): Long

        @JvmStatic private external fun played(
            handle: Long,
            chunk: FloatArray,
        ): Int

        @JvmStatic private external fun heard(
            handle: Long,
            chunk: FloatArray,
            delay: Int,
        ): Int

        @JvmStatic private external fun statistics(handle: Long): IntArray

        @JvmStatic private external fun destroy(handle: Long)
    }
}

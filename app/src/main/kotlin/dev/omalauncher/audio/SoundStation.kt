package dev.omalauncher.audio

import android.media.AudioTimestamp
import android.media.AudioTrack

object SoundStation {
    const val RATE = 16000
    private const val SPAN = RATE * 4
    private const val NANOS = 1_000_000_000L

    private val sound = FloatArray(SPAN)
    private val stamps = LongArray(SPAN) { -1 }

    @Volatile var lastHeard = 0L
        private set

    @Volatile private var listeners = 0

    val wanted get() = listeners > 0

    @Synchronized
    fun listen(on: Boolean) {
        listeners = (listeners + if (on) 1 else -1).coerceAtLeast(0)
    }

    fun index(nanos: Long): Long = nanos / 1000 * RATE / 1_000_000

    fun playing(now: Long = System.nanoTime()) = lastHeard > now

    fun add(
        start: Long,
        pcm: FloatArray,
        from: Int,
        frames: Int,
        channels: Int,
        rate: Int,
    ) {
        if (frames <= 0) return
        val first = index(start)
        val count = (frames.toLong() * RATE / rate).toInt()
        synchronized(this) {
            for (k in 0 until count) {
                val at = k.toDouble() * rate / RATE
                val i = at.toInt().coerceAtMost(frames - 1)
                val j = (i + 1).coerceAtMost(frames - 1)
                val t = (at - i).toFloat()
                var a = 0f
                var b = 0f
                for (c in 0 until channels) {
                    a += pcm[from + i * channels + c]
                    b += pcm[from + j * channels + c]
                }
                val value = (a + (b - a) * t) / channels
                val slot = first + k
                val s = Math.floorMod(slot, SPAN.toLong()).toInt()
                if (stamps[s] != slot) {
                    stamps[s] = slot
                    sound[s] = 0f
                }
                sound[s] += value
            }
        }
        val end = start + frames.toLong() * NANOS / rate
        if (end > lastHeard) lastHeard = end
    }

    fun take(
        first: Long,
        into: FloatArray,
    ) {
        synchronized(this) {
            for (k in into.indices) {
                val slot = first + k
                val s = Math.floorMod(slot, SPAN.toLong()).toInt()
                into[k] = if (stamps[s] == slot) sound[s] else 0f
            }
        }
    }

    class Clock(
        private val track: AudioTrack,
        private val rate: Int,
    ) {
        private val stamp = AudioTimestamp()
        private var known = false
        private var calls = 0

        fun heardAt(frame: Long): Long {
            if (calls++ % REFRESH == 0) known = track.getTimestamp(stamp)
            if (known) return stamp.nanoTime + (frame - stamp.framePosition) * NANOS / rate
            val head = track.playbackHeadPosition.toLong() and 0xffffffffL
            return System.nanoTime() + (frame - head) * NANOS / rate + GUESS_NANOS
        }

        private companion object {
            const val REFRESH = 8
            const val GUESS_NANOS = 40_000_000L
        }
    }
}

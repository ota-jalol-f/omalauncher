package dev.omalauncher.linux

internal class SoundPace(
    private val rate: Int,
    private val chunk: Int,
) {
    private val chunkNanos = chunk * 1_000_000_000L / rate
    var target = rate * START_MS / 1000
        private set
    private var written = 0
    private var due = 0L
    private var queued = 0f
    private var underruns = -1
    private var filling = true

    fun next(
        now: Long,
        played: Int,
        underruns: Int,
    ): Long {
        written += chunk
        val left = written - played
        if (left < 0 || now - due > STALL_NANOS) restart(now, played)
        if (this.underruns in 0 until underruns) {
            target = minOf(target + rate * STEP_MS / 1000, rate * MOST_MS / 1000)
            filling = true
        }
        this.underruns = underruns
        if (filling) {
            due = now
            queued = target.toFloat()
            if (written - played < target) return 0
            filling = false
        }
        queued += (written - played - queued) * SMOOTHING
        val off = ((queued - target) / target).coerceIn(-1f, 1f)
        due += chunkNanos + (chunkNanos * off * MOST_CHANGE).toLong()
        return due - now
    }

    private fun restart(
        now: Long,
        played: Int,
    ) {
        written = maxOf(written, played + chunk)
        due = now
        filling = true
    }

    private companion object {
        const val START_MS = 50
        const val STEP_MS = 10
        const val MOST_MS = 160
        const val SMOOTHING = 0.01f
        const val MOST_CHANGE = 0.02f
        const val STALL_NANOS = 100_000_000L
    }
}

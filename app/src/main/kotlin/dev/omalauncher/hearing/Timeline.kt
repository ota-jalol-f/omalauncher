package dev.omalauncher.hearing

import dev.omalauncher.audio.AudioBus

class Timeline(
    private val window: Int,
    private val hop: Int,
    private val diarize: (FloatArray) -> List<Local>,
) {
    class Local(
        val start: Float,
        val end: Float,
        val name: String,
    )

    class Run(
        val from: Long,
        val to: Long,
        val name: String,
    )

    data class Part(
        val speaker: String?,
        val text: String,
    )

    private val buf = FloatArray(window)

    private var filled = 0

    private var endAt = 0L

    private var since = 0

    private var covered = 0L

    private val runs = ArrayDeque<Run>()

    fun feed(
        samples: FloatArray,
        at: Long,
    ) {
        val n = minOf(samples.size, window)
        System.arraycopy(buf, n, buf, 0, window - n)
        System.arraycopy(samples, samples.size - n, buf, window - n, n)
        filled = minOf(window, filled + samples.size)
        endAt = at
        since += samples.size
        if (since >= hop) pass()
    }

    fun upTo(at: Long) {
        if (covered < at && since > 0) pass()
    }

    private fun pass() {
        val start = endAt - filled * 1000L / AudioBus.RATE
        val from = maxOf(covered, start)
        for (l in diarize(buf.copyOfRange(window - filled, window))) {
            val a = maxOf(start + (l.start * 1000).toLong(), from)
            val b = start + (l.end * 1000).toLong()
            if (b > a) runs += Run(a, b, l.name)
        }
        covered = endAt
        since = 0
        while (runs.isNotEmpty() && runs.first().to < endAt - KEEP_MS) runs.removeFirst()
    }

    fun who(at: Long): String? = runs.filter { at >= it.from && at < it.to }.map { it.name }.distinct().sorted().joinToString("+").ifEmpty { null }

    fun dominant(
        from: Long,
        to: Long,
    ): String? {
        val time = HashMap<String, Long>()
        for (r in runs) {
            val o = minOf(r.to, to) - maxOf(r.from, from)
            if (o > 0) time[r.name] = (time[r.name] ?: 0) + o
        }
        return time.maxByOrNull { it.value }?.key
    }

    fun parts(
        tokens: Array<String>,
        times: FloatArray,
        startAt: Long,
    ): List<Part> {
        if (tokens.isEmpty() || tokens.size != times.size) return emptyList()
        val labels = times.map { who(startAt + (it * 1000).toLong()) }
        val out = ArrayList<Pair<String?, StringBuilder>>()
        for ((i, token) in tokens.withIndex()) {
            val label = labels[i]
            val last = out.lastOrNull()
            when {
                last == null -> out += label to StringBuilder(token)
                label == null || label == last.first -> last.second.append(token)
                last.first == null -> out[out.lastIndex] = label to last.second.append(token)
                else -> out += label to StringBuilder(token)
            }
        }
        return out.map { (speaker, text) -> Part(speaker, text.toString().replace('▁', ' ').trim()) }.filter { it.text.isNotBlank() }
    }

    companion object {
        private const val KEEP_MS = 60_000L
    }
}

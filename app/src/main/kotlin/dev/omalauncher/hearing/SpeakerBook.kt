package dev.omalauncher.hearing

import kotlin.math.sqrt

class SpeakerBook {
    private class Voice(
        val name: String,
        val sum: FloatArray,
    )

    private val voices = ArrayList<Voice>()

    val size @Synchronized get() = voices.size

    @Volatile
    var lastScore = -1f
        private set

    @Synchronized
    fun who(
        print: FloatArray,
        long: Boolean,
    ): String? {
        val p = unit(print)
        val (best, score) = voices.map { it to dot(unit(it.sum), p) }.maxByOrNull { it.second } ?: (null to -1f)
        lastScore = score
        val same = Tuning.VOICE_SAME.value
        if (best != null && score >= (if (long) same else same * Tuning.VOICE_LOOSER.value)) {
            if (long && score >= Tuning.VOICE_SURE.value) for (i in p.indices) best.sum[i] += p[i]
            return best.name
        }
        if (!long) return null
        return Voice(name(voices.size), p).also { voices += it }.name
    }

    companion object {
        const val SAME = 0.5f

        const val SURE = 0.65f

        const val LOOSER = 0.8f

        fun name(i: Int) = if (i < 26) ('A' + i).toString() else "S${i + 1}"

        private fun dot(
            a: FloatArray,
            b: FloatArray,
        ): Float {
            var s = 0f
            for (i in a.indices) s += a[i] * b[i]
            return s
        }

        private fun unit(v: FloatArray): FloatArray {
            val n = sqrt(dot(v, v)).takeIf { it > 0f } ?: 1f
            return FloatArray(v.size) { v[it] / n }
        }
    }
}

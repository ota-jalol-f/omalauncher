package dev.omalauncher.hearing

import kotlin.math.sqrt

object Turns {
    fun split(
        prints: List<FloatArray?>,
        hop: Int,
        window: Int,
        total: Int,
        shortest: Int,
        apart: Float,
    ): List<IntRange> {
        val starts = ArrayList<Int>()
        starts += 0
        var voice: FloatArray? = null
        var k = 0
        while (k < prints.size) {
            val p = prints[k]?.let(::unit)
            if (p == null) {
                k++
                continue
            }
            val now = voice
            if (now == null) {
                voice = p.copyOf()
                k++
                continue
            }
            val next = prints.getOrNull(k + 1)?.let(::unit)
            val away = dot(unit(now), p) < apart && (next == null || dot(unit(now), next) < apart)
            if (away) {
                val at = k * hop + (window - hop) / 2
                if (at - starts.last() >= shortest && total - at >= shortest) starts += at
                voice = p.copyOf()
            } else {
                for (i in now.indices) now[i] += p[i]
            }
            k++
        }
        return starts.mapIndexed { i, s -> s until (starts.getOrNull(i + 1) ?: total) }
    }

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

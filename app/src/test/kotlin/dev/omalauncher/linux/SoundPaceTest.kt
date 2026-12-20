package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundPaceTest {
    private class Speaker(
        private val speed: Double,
        private val burst: Int,
    ) {
        val reads = ArrayList<Long>()
        var lowest = Int.MAX_VALUE
        var late = 0L

        fun run(seconds: Int): Speaker {
            val pace = SoundPace(48000, 512)
            var now = 0L
            var written = 0
            var starved = 0
            var began = -1L
            while (now < seconds * 1_000_000_000L) {
                written += 512
                reads += now
                if (began < 0 && written >= pace.target) began = now
                val wanted = if (began < 0) 0 else ((now - began) * speed * 48 / 1_000_000).toInt() / burst * burst
                val played = minOf(wanted, written)
                if (reads.size > 100) lowest = minOf(lowest, written - played)
                if (wanted > written) starved++
                now += maxOf(0, pace.next(now, played, starved)) + late
            }
            return this
        }
    }

    @Test fun soundIsAskedForEvenlyThoughTheSpeakerTakesItInBursts() {
        val reads = Speaker(1.0, 1920).run(30).reads.drop(400)
        val gaps = reads.zipWithNext { a, b -> (b - a) / 1e6 }
        assertTrue("gaps ${gaps.min()}..${gaps.max()}", gaps.min() > 10.3 && gaps.max() < 11.0)
    }

    @Test fun aSpeakerWithItsOwnClockNeitherStarvesNorFallsBehind() {
        for (speed in listOf(0.9995, 1.0005)) {
            val s = Speaker(speed, 1920).run(600)
            assertTrue("lowest ${s.lowest}", s.lowest > 0)
            assertEquals(speed, s.reads.size * 512 / 48000.0 / 600, 0.0005)
        }
    }
}

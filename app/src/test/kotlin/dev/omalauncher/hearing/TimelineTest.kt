package dev.omalauncher.hearing

import dev.omalauncher.audio.AudioBus
import org.junit.Assert.assertEquals
import org.junit.Test

class TimelineTest {
    private val second = AudioBus.RATE

    private fun fed(
        speakers: (Long) -> String,
        seconds: Int,
    ): Timeline {
        var clock = 0L
        val t =
            Timeline(5 * second, second) { x ->
                val start = clock - x.size * 1000L / second
                (0 until x.size / second).map { k -> Timeline.Local(k.toFloat(), k + 1f, speakers(start + k * 1000L)) }
            }
        repeat(seconds) {
            clock += 1000
            t.feed(FloatArray(second), clock)
        }
        return t
    }

    @Test fun eachSecondKeepsTheSpeakerTheLatestPassGaveIt() {
        val t = fed({ at -> if (at < 3000) "A" else "B" }, 6)
        assertEquals("A", t.who(2500))
        assertEquals("B", t.who(3500))
        assertEquals("B", t.dominant(2000, 6000))
    }

    @Test fun aPhraseIsSplitWhereTheSpeakerChanges() {
        val t = fed({ at -> if (at < 3000) "A" else "B" }, 6)
        val parts = t.parts(arrayOf("你", "好", "。", "謝", "謝"), floatArrayOf(0.2f, 0.6f, 0.9f, 1.2f, 1.8f), 2000)
        assertEquals(listOf(Timeline.Part("A", "你好。"), Timeline.Part("B", "謝謝")), parts)
    }

    @Test fun wordsNobodyIsHeardSayingJoinTheirNeighbours() {
        val t = fed({ "A" }, 3)
        val parts = t.parts(arrayOf("▁hello", "▁there"), floatArrayOf(0.5f, 1.5f), 2000)
        assertEquals(listOf(Timeline.Part("A", "hello there")), parts)
    }

    @Test fun twoAtOnceAreBoth() {
        var clock = 0L
        val t =
            Timeline(5 * second, second) { x ->
                listOf(Timeline.Local(0f, x.size.toFloat() / second, "A"), Timeline.Local(0f, x.size.toFloat() / second, "B"))
            }
        repeat(2) {
            clock += 1000
            t.feed(FloatArray(second), clock)
        }
        assertEquals("A+B", t.who(1500))
    }

    @Test fun theTailIsLabelledWhenAPhraseEndsBetweenPasses() {
        var passes = 0
        val t =
            Timeline(5 * second, second) { x ->
                passes++
                listOf(Timeline.Local(0f, x.size.toFloat() / second, "A"))
            }
        t.feed(FloatArray(second), 1000)
        t.feed(FloatArray(second / 2), 1500)
        assertEquals(null, t.who(1200))
        t.upTo(1500)
        assertEquals("A", t.who(1200))
        assertEquals(2, passes)
    }
}

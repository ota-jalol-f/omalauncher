package dev.omalauncher.audio

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

class BargeInTest {
    private fun frame(db: Double): FloatArray {
        val amplitude = 10.0.pow(db / 20) * sqrt(2.0)
        return FloatArray(AudioBus.FRAME) { (amplitude * sin(2 * PI * 220 * it / AudioBus.RATE)).toFloat() }
    }

    private fun fires(vararg parts: Pair<Double, Int>): Int {
        val b = BargeIn(null)
        var n = 0
        for ((db, frames) in parts) repeat(frames) { if (b.add(frame(db))) n++ }
        return n
    }

    @Test fun aCloseVoiceStopsThePhoneOnce() = assertEquals(1, fires(-60.0 to 50, -22.0 to 40))

    @Test fun aShortKnockDoesNot() = assertEquals(0, fires(-60.0 to 50, -20.0 to 5, -60.0 to 20))

    @Test fun aBarsSteadyNoiseDoesNot() = assertEquals(0, fires(-30.0 to 400))

    @Test fun distantVoicesDoNot() = assertEquals(0, fires(-60.0 to 50, -44.0 to 60))

    private fun firesOverItsOwnVoice(
        echoDb: Double,
        voiceDb: Double,
    ): Int {
        val b = BargeIn(null)
        var n = 0
        repeat(10) { b.add(frame(-60.0)) }
        b.learning = true
        repeat(20) { b.add(frame(echoDb)) }
        b.learning = false
        repeat(20) { if (b.add(frame(echoDb))) n++ }
        repeat(40) { if (b.add(frame(voiceDb))) n++ }
        return n
    }

    @Test fun thePhonesOwnLoudVoiceDoesNotStopIt() = assertEquals(0, firesOverItsOwnVoice(-25.0, -22.0))

    @Test fun aVoiceWellOverThePhonesOwnStopsIt() = assertEquals(1, firesOverItsOwnVoice(-25.0, -14.0))
}

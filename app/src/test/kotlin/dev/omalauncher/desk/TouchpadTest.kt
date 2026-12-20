package dev.omalauncher.desk

import dev.omalauncher.desk.input.PadGesture
import dev.omalauncher.desk.input.PadOutput
import dev.omalauncher.desk.input.PadScheduler
import dev.omalauncher.desk.input.PadTuning
import dev.omalauncher.desk.input.Touchpad
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TouchpadTest {
    private class Recorder : PadOutput {
        var x = 0f
        var y = 0f
        val events = ArrayList<String>()
        var scrollH = 0f
        var scrollV = 0f

        override fun move(
            dx: Float,
            dy: Float,
        ) {
            x += dx
            y += dy
        }

        override fun button(
            button: Int,
            down: Boolean,
        ) {
            events += "b$button${if (down) "down" else "up"}"
        }

        override fun scroll(
            horizontal: Float,
            vertical: Float,
        ) {
            scrollH += horizontal
            scrollV += vertical
        }

        override fun gesture(gesture: PadGesture) {
            events += gesture.name
        }
    }

    private class Clock : PadScheduler {
        var now = 0L
        private val tasks = ArrayList<Pair<Long, () -> Unit>>()

        override fun post(
            delayMs: Long,
            task: () -> Unit,
        ): Any {
            val entry = (now + delayMs) to task
            tasks += entry
            return entry
        }

        override fun cancel(token: Any?) {
            tasks.remove(token)
        }

        fun advance(ms: Long) {
            val until = now + ms
            while (true) {
                val next = tasks.filter { it.first <= until }.minByOrNull { it.first } ?: break
                tasks.remove(next)
                now = next.first
                next.second()
            }
            now = until
        }
    }

    private val out = Recorder()
    private val clock = Clock()
    private val pad = Touchpad(PadTuning(density = 1f), out, clock)

    private fun one(
        action: Int,
        x: Float,
        y: Float,
    ) = pad.touch(action, clock.now, 1, floatArrayOf(x), floatArrayOf(y))

    private fun two(
        action: Int,
        x: Float,
        y: Float,
        index: Int = 0,
    ) = pad.touch(action, clock.now, 2, floatArrayOf(x, x + 100), floatArrayOf(y, y), index)

    @Test
    fun tapClicks() {
        one(Touchpad.DOWN, 100f, 100f)
        clock.advance(80)
        one(Touchpad.UP, 101f, 100f)
        assertEquals(listOf("b1down", "b1up"), out.events)
    }

    @Test
    fun slowHoldIsNoClick() {
        one(Touchpad.DOWN, 100f, 100f)
        clock.advance(600)
        one(Touchpad.UP, 100f, 100f)
        assertEquals(listOf("b2down", "b2up"), out.events)
    }

    @Test
    fun movingMovesWithGain() {
        one(Touchpad.DOWN, 100f, 100f)
        for (i in 1..10) {
            clock.advance(8)
            one(Touchpad.MOVE, 100f + i * 2, 100f)
        }
        one(Touchpad.UP, 120f, 100f)
        assertTrue(out.x > 20f)
        assertEquals(0f, out.y, 0.001f)
        assertTrue(out.events.isEmpty())
    }

    @Test
    fun secondFingerDoesNotJump() {
        one(Touchpad.DOWN, 100f, 100f)
        clock.advance(8)
        one(Touchpad.MOVE, 110f, 100f)
        val before = out.x
        pad.touch(Touchpad.POINTER_DOWN, clock.now, 2, floatArrayOf(110f, 400f), floatArrayOf(100f, 900f), 1)
        clock.advance(8)
        pad.touch(Touchpad.MOVE, clock.now, 2, floatArrayOf(110f, 400f), floatArrayOf(100f, 900f))
        pad.touch(Touchpad.POINTER_UP, clock.now, 2, floatArrayOf(110f, 400f), floatArrayOf(100f, 900f), 1)
        clock.advance(8)
        one(Touchpad.MOVE, 111f, 100f)
        assertTrue(abs(out.x - before) < 10f)
        assertEquals(0f, out.y, 0.001f)
    }

    @Test
    fun twoFingerTapIsRightClick() {
        one(Touchpad.DOWN, 100f, 100f)
        two(Touchpad.POINTER_DOWN, 100f, 100f, 1)
        clock.advance(60)
        two(Touchpad.POINTER_UP, 100f, 100f, 1)
        one(Touchpad.UP, 100f, 100f)
        assertEquals(listOf("b2down", "b2up"), out.events)
    }

    @Test
    fun twoFingersScrollNaturally() {
        one(Touchpad.DOWN, 100f, 100f)
        two(Touchpad.POINTER_DOWN, 100f, 100f, 1)
        for (i in 1..20) {
            clock.advance(8)
            two(Touchpad.MOVE, 100f, 100f + i * 4)
        }
        assertTrue(out.scrollV > 1f)
        assertEquals(0f, out.scrollH, 0.001f)
        assertEquals(0f, out.x, 0.001f)
    }

    @Test
    fun doubleTapDrag() {
        one(Touchpad.DOWN, 100f, 100f)
        clock.advance(60)
        one(Touchpad.UP, 100f, 100f)
        clock.advance(100)
        one(Touchpad.DOWN, 100f, 100f)
        for (i in 1..5) {
            clock.advance(8)
            one(Touchpad.MOVE, 100f + i * 3, 100f)
        }
        one(Touchpad.UP, 115f, 100f)
        assertEquals(listOf("b1down", "b1up", "b1down", "b1up"), out.events)
        assertTrue(out.x > 10f)
    }

    @Test
    fun threeFingersSwitch() {
        val xs = floatArrayOf(100f, 150f, 200f)
        val ys = floatArrayOf(100f, 100f, 100f)
        pad.touch(Touchpad.DOWN, clock.now, 1, xs, ys)
        pad.touch(Touchpad.POINTER_DOWN, clock.now, 2, xs, ys, 1)
        pad.touch(Touchpad.POINTER_DOWN, clock.now, 3, xs, ys, 2)
        for (i in 1..20) {
            clock.advance(8)
            pad.touch(Touchpad.MOVE, clock.now, 3, FloatArray(3) { xs[it] + i * 7 }, ys)
        }
        pad.touch(Touchpad.UP, clock.now, 1, xs, ys)
        assertEquals("SWITCH_START", out.events.first())
        assertEquals("SWITCH_END", out.events.last())
        assertEquals(2, out.events.count { it == "SWITCH_NEXT" })
    }

    @Test
    fun threeFingersUpShowOverview() {
        val xs = floatArrayOf(100f, 150f, 200f)
        pad.touch(Touchpad.DOWN, clock.now, 1, xs, floatArrayOf(300f, 300f, 300f))
        pad.touch(Touchpad.POINTER_DOWN, clock.now, 3, xs, floatArrayOf(300f, 300f, 300f), 2)
        for (i in 1..10) {
            clock.advance(8)
            pad.touch(Touchpad.MOVE, clock.now, 3, xs, FloatArray(3) { 300f - i * 8 })
        }
        assertEquals(listOf("OVERVIEW"), out.events)
    }

    private val darkPad = Touchpad(PadTuning(density = 1f, doubleTapWakes = true), out, clock)

    private fun darkTap() {
        darkPad.touch(Touchpad.DOWN, clock.now, 1, floatArrayOf(100f), floatArrayOf(100f))
        clock.advance(60)
        darkPad.touch(Touchpad.UP, clock.now, 1, floatArrayOf(100f), floatArrayOf(100f))
    }

    @Test
    fun inTheDarkADoubleTapWakesAndClicksNothing() {
        darkTap()
        clock.advance(120)
        darkTap()
        clock.advance(1000)
        assertEquals(listOf("DOUBLE_TAP"), out.events)
    }

    @Test
    fun inTheDarkASingleTapStillClicks() {
        darkTap()
        assertTrue(out.events.isEmpty())
        clock.advance(400)
        assertEquals(listOf("b1down", "b1up"), out.events)
    }
}

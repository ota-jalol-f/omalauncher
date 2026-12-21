package dev.omalauncher.ui.desk

import android.view.Choreographer
import androidx.annotation.AnyThread
import androidx.annotation.MainThread
import dev.omalauncher.desk.input.Touchpad
import dev.omalauncher.desk.shell.HardwareMice
import kotlin.math.hypot

class DeskMouse(
    private val screen: () -> DeskScreen?,
    private val speed: () -> Float,
    private val accelerated: () -> Boolean,
) {
    private class Step(
        var dx: Int,
        var dy: Int,
        var wheel: Int,
        var sideways: Int,
        val buttons: Int,
    )

    private val steps = ArrayDeque<Step>()
    private var scheduled = false
    private var pressed = 0
    private var lastFrame = 0L
    private val frame = Choreographer.FrameCallback { apply(it) }

    @AnyThread
    fun arrived(
        dx: Int,
        dy: Int,
        wheel: Int,
        sideways: Int,
        buttons: Int,
    ) {
        val post =
            synchronized(steps) {
                val last = steps.lastOrNull()
                if (last != null && last.buttons == buttons) {
                    last.dx += dx
                    last.dy += dy
                    last.wheel += wheel
                    last.sideways += sideways
                } else {
                    steps.addLast(Step(dx, dy, wheel, sideways, buttons))
                }
                !scheduled.also { scheduled = true }
            }
        if (post) android.os.Handler(android.os.Looper.getMainLooper()).post { Choreographer.getInstance().postFrameCallback(frame) }
    }

    @MainThread
    private fun apply(now: Long) {
        val all = synchronized(steps) { steps.toList().also { steps.clear(); scheduled = false } }
        val elapsed = ((now - lastFrame) / 1_000_000.0).coerceIn(MIN_FRAME_MS, MAX_FRAME_MS)
        lastFrame = now
        val s = screen() ?: return
        val travelled = hypot(all.sumOf { it.dx }.toDouble(), all.sumOf { it.dy }.toDouble())
        val gain = if (accelerated()) acceleration(travelled / elapsed).toFloat() else 1f
        val scale = speed() * gain / s.style.density
        for (step in all) {
            if (step.dx != 0 || step.dy != 0) s.move(step.dx * scale, step.dy * scale)
            for ((bit, button) in BUTTONS) {
                val now = step.buttons and bit != 0
                if (now != (pressed and bit != 0)) s.button(button, now)
            }
            if (step.buttons and HardwareMice.BACK != 0 && pressed and HardwareMice.BACK == 0) s.back()
            pressed = step.buttons
            if (step.wheel != 0 || step.sideways != 0) s.scroll(step.sideways / HardwareMice.NOTCH.toFloat(), step.wheel / HardwareMice.NOTCH.toFloat())
        }
    }

    internal companion object {
        private const val MIN_FRAME_MS = 4.0
        private const val MAX_FRAME_MS = 50.0
        private const val SLOW = 0.07
        private const val THRESHOLD = 0.4
        private const val INCLINE = 1.1
        private const val MAX_GAIN = 3.0

        fun acceleration(countsPerMs: Double): Double =
            when {
                countsPerMs < SLOW -> 10 * countsPerMs + 0.3
                countsPerMs < THRESHOLD -> 1.0
                else -> minOf(MAX_GAIN, 1 + INCLINE * (countsPerMs - THRESHOLD))
            }

        private val BUTTONS = listOf(HardwareMice.LEFT to Touchpad.BUTTON_PRIMARY, HardwareMice.RIGHT to Touchpad.BUTTON_SECONDARY, HardwareMice.MIDDLE to Touchpad.BUTTON_TERTIARY)
    }
}

package dev.omalauncher.ui.desk

import android.view.Choreographer
import androidx.annotation.AnyThread
import androidx.annotation.MainThread
import dev.omalauncher.desk.input.Touchpad
import dev.omalauncher.desk.shell.HardwareMice

class DeskMouse(
    private val screen: () -> DeskScreen?,
    private val speed: () -> Float,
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
    private val frame = Choreographer.FrameCallback { apply() }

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
    private fun apply() {
        val all = synchronized(steps) { steps.toList().also { steps.clear(); scheduled = false } }
        val s = screen() ?: return
        val scale = speed() / s.style.density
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

    private companion object {
        val BUTTONS = listOf(HardwareMice.LEFT to Touchpad.BUTTON_PRIMARY, HardwareMice.RIGHT to Touchpad.BUTTON_SECONDARY, HardwareMice.MIDDLE to Touchpad.BUTTON_TERTIARY)
    }
}

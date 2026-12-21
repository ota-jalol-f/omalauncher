package dev.omalauncher.ui.desk

import android.graphics.Point
import android.os.Handler
import android.os.Looper
import android.view.Display
import androidx.annotation.MainThread
import kotlin.concurrent.thread

@MainThread
class MonitorMode(
    private val host: DeskHost,
) {
    private val main = Handler(Looper.getMainLooper())
    private var trial: String? = null
    private var secondsLeft = 0

    val current get() = trial ?: host.prefs.monitorMode.orEmpty()

    fun options(display: Display): List<String> {
        val native = native(display)
        return supported(display).filter { it != native }.take(MAX_OPTIONS)
    }

    fun apply() {
        val display = host.screen?.display ?: return
        if (!host.shell.up) return
        val (w, h) = sizeOf(current, native(display), supported(display)).split('x').map { it.toInt() }
        val now = Point()
        @Suppress("DEPRECATION")
        display.getRealSize(now)
        if (now.x == w && now.y == h) return
        val id = display.displayId
        thread(name = "desk-mode") { host.shell.displaySize(id, w, h) }
    }

    fun tryOut(mode: String) {
        if (mode == current) return
        trial = mode
        secondsLeft = TRIAL_SECONDS
        apply()
        host.screen?.askKeepResolution(secondsLeft)
        main.removeCallbacks(tick)
        main.postDelayed(tick, 1000)
    }

    fun keep() {
        host.prefs.monitorMode = trial?.ifEmpty { null }
        end()
    }

    fun goBack() {
        if (trial == null) return
        end()
        apply()
    }

    private fun end() {
        trial = null
        main.removeCallbacks(tick)
        host.screen?.resolutionAnswered()
    }

    private val tick =
        object : Runnable {
            override fun run() {
                secondsLeft--
                if (secondsLeft <= 0) return goBack()
                host.screen?.askKeepResolution(secondsLeft)
                main.postDelayed(this, 1000)
            }
        }

    private fun native(display: Display) = display.mode.let { "${it.physicalWidth}x${it.physicalHeight}" }

    private fun supported(display: Display) =
        display.supportedModes
            .sortedByDescending { it.physicalWidth * it.physicalHeight }
            .map { "${it.physicalWidth}x${it.physicalHeight}" }
            .distinct()

    companion object {
        const val TRIAL_SECONDS = 15
        private const val MAX_OPTIONS = 3

        fun sizeOf(
            chosen: String,
            native: String,
            supported: List<String>,
        ) = if (chosen in supported) chosen else native
    }
}

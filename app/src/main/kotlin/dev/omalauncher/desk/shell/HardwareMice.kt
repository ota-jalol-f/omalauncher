package dev.omalauncher.desk.shell

import android.view.InputDevice
import java.io.File
import kotlin.concurrent.thread

internal class HardwareMice(
    private val ready: () -> Boolean,
    private val log: (String) -> Unit,
    private val moved: (dx: Int, dy: Int, wheel: Int, sideways: Int, buttons: Int) -> Unit,
) {
    private val held = HashMap<String, Held>()

    private class Held(
        val fd: Int,
    ) {
        @Volatile var wanted = true
    }

    @Synchronized
    fun hold(on: Boolean) {
        if (!ready()) return
        if (!on) {
            held.values.forEach { it.wanted = false }
            held.clear()
            return
        }
        val mice = mice()
        if (mice.isEmpty()) return
        for (node in File("/dev/input").listFiles { f -> f.name.startsWith("event") }.orEmpty()) {
            if (node.path !in held) take(node.path, mice)
        }
    }

    private fun take(
        path: String,
        mice: Set<String>,
    ) {
        val fd = EventNode.open(path)
        if (fd < 0) return
        val known = EventNode.describe(fd)?.split(':', limit = 3)?.take(2)?.joinToString(":") in mice && EventNode.pointer(fd)
        val refused = if (known) EventNode.grab(fd, true) else 0
        if (!known || refused != 0) {
            if (refused != 0) log("mouse $path not taken: $refused")
            return EventNode.close(fd)
        }
        log("mouse $path taken")
        val mine = Held(fd)
        held[path] = mine
        thread(name = "desk-mouse", isDaemon = true) { read(path, mine) }
    }

    private fun read(
        path: String,
        mine: Held,
    ) {
        val events = IntArray(3 * 64)
        var dx = 0
        var dy = 0
        var wheel = 0
        var sideways = 0
        var fineWheel = false
        var fineSideways = false
        var buttons = 0
        var sent = 0
        while (mine.wanted) {
            val n = EventNode.events(mine.fd, events)
            if (n < 0) break
            for (i in 0 until n) {
                val type = events[3 * i]
                val code = events[3 * i + 1]
                val value = events[3 * i + 2]
                when (type) {
                    EV_REL ->
                        when (code) {
                            REL_X -> dx += value
                            REL_Y -> dy += value
                            REL_WHEEL_HI_RES -> {
                                fineWheel = true
                                wheel += value
                            }
                            REL_WHEEL -> if (!fineWheel) wheel += value * NOTCH
                            REL_HWHEEL_HI_RES -> {
                                fineSideways = true
                                sideways += value
                            }
                            REL_HWHEEL -> if (!fineSideways) sideways += value * NOTCH
                        }
                    EV_KEY -> BUTTONS[code]?.let { bit -> buttons = if (value != 0) buttons or bit else buttons and bit.inv() }
                    EV_SYN ->
                        if (code == SYN_REPORT && (dx != 0 || dy != 0 || wheel != 0 || sideways != 0 || buttons != sent)) {
                            moved(dx, dy, wheel, sideways, buttons)
                            dx = 0
                            dy = 0
                            wheel = 0
                            sideways = 0
                            sent = buttons
                        }
                }
            }
        }
        if (sent != 0) moved(0, 0, 0, 0, 0)
        EventNode.grab(mine.fd, false)
        EventNode.close(mine.fd)
        synchronized(this) { if (held[path] === mine) held -= path }
        log("mouse $path given back")
    }

    private fun mice(): Set<String> =
        InputDevice.getDeviceIds().toList()
            .mapNotNull { InputDevice.getDevice(it) }
            .filter { !it.isVirtual && it.isExternal && it.supportsSource(InputDevice.SOURCE_MOUSE) && !it.supportsSource(InputDevice.SOURCE_TOUCHPAD) }
            .map { "${it.vendorId}:${it.productId}" }
            .toSet()

    companion object {
        const val NOTCH = 120
        const val LEFT = 1
        const val RIGHT = 2
        const val MIDDLE = 4
        const val BACK = 8
        const val FORWARD = 16
        private const val EV_SYN = 0
        private const val EV_KEY = 1
        private const val EV_REL = 2
        private const val SYN_REPORT = 0
        private const val REL_X = 0
        private const val REL_Y = 1
        private const val REL_HWHEEL = 6
        private const val REL_WHEEL = 8
        private const val REL_WHEEL_HI_RES = 11
        private const val REL_HWHEEL_HI_RES = 12
        private val BUTTONS = mapOf(0x110 to LEFT, 0x111 to RIGHT, 0x112 to MIDDLE, 0x113 to BACK, 0x114 to FORWARD)
    }
}

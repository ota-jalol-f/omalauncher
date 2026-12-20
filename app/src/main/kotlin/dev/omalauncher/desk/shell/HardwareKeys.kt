package dev.omalauncher.desk.shell

import android.annotation.SuppressLint
import android.os.Handler
import android.view.InputDevice
import android.view.KeyEvent
import java.io.File
import kotlin.concurrent.thread

@SuppressLint("UnsafeDynamicallyLoadedCode")
internal class HardwareKeys(
    libraries: File,
    private val handler: Handler,
    private val log: (String) -> Unit,
    private val key: (device: Int, code: Int, value: Int) -> Unit,
) {
    private val ready = runCatching { System.load(File(libraries, "libdeskkeys.so").path) }.onFailure { log("no keyboards: $it") }.isSuccess
    private val held = HashMap<String, Held>()
    private var twin = NONE
    private val twinDown = HashSet<Int>()

    private class Held(
        val fd: Int,
        val device: Int,
    ) {
        @Volatile var wanted = true
        val down = HashSet<Int>()
    }

    @Synchronized
    fun hold(on: Boolean) {
        if (!ready) return
        if (!on) {
            held.values.forEach { it.wanted = false }
            held.clear()
            dropTwin()
            return
        }
        val keyboards = keyboards()
        if (keyboards.isEmpty()) return
        for (node in File("/dev/input").listFiles { f -> f.name.startsWith("event") }.orEmpty()) {
            if (node.path !in held) take(node.path, keyboards)
        }
    }

    @Synchronized
    fun pass(event: KeyEvent): Boolean {
        if (twin < 0 || held.values.none { it.device == event.deviceId }) return false
        if (event.repeatCount == 0) press(event.scanCode, event.action == KeyEvent.ACTION_DOWN)
        return true
    }

    private fun press(
        code: Int,
        down: Boolean,
    ) {
        if (if (down) !twinDown.add(code) else !twinDown.remove(code)) return
        val problem = EventNode.write(twin, code, down)
        if (problem != 0) log("twin keyboard: $problem")
    }

    @Synchronized
    private fun lift(code: Int) {
        if (twin >= 0 && held.values.none { code in it.down }) press(code, false)
    }

    private fun take(
        path: String,
        keyboards: Map<String, InputDevice>,
    ) {
        val fd = EventNode.open(path)
        if (fd < 0) return
        val device = EventNode.describe(fd)?.let(keyboards::get)
        val refused = if (device == null) 0 else EventNode.grab(fd, true)
        if (device == null || refused != 0) {
            if (refused != 0) log("keyboard $path not taken: $refused")
            return EventNode.close(fd)
        }
        log("keyboard $path taken")
        val mine = Held(fd, device.id)
        held[path] = mine
        if (twin < 0) {
            twin = EventNode.create(DeskProtocol.KEYBOARD_NAME, device.vendorId, device.productId)
            log("twin keyboard: $twin")
        }
        thread(name = "desk-keyboard", isDaemon = true) { read(path, mine) }
    }

    private fun read(
        path: String,
        mine: Held,
    ) {
        val keys = IntArray(64)
        while (mine.wanted) {
            val n = EventNode.read(mine.fd, keys)
            if (n < 0) break
            for (i in 0 until n) happened(mine, keys[2 * i], keys[2 * i + 1])
        }
        for (code in mine.down.toList()) happened(mine, code, UP)
        EventNode.grab(mine.fd, false)
        EventNode.close(mine.fd)
        synchronized(this) {
            if (held[path] === mine) held -= path
            if (held.isEmpty()) dropTwin()
        }
        log("keyboard $path given back")
    }

    private fun happened(
        mine: Held,
        code: Int,
        value: Int,
    ) {
        synchronized(this) { if (value == UP) mine.down -= code else mine.down += code }
        key(mine.device, code, value)
        if (value == UP) handler.postDelayed({ lift(code) }, LIFT_MS)
    }

    private fun dropTwin() {
        if (twin >= 0) EventNode.close(twin)
        twin = NONE
        twinDown.clear()
    }

    private fun keyboards(): Map<String, InputDevice> =
        InputDevice.getDeviceIds().toList()
            .mapNotNull { InputDevice.getDevice(it) }
            .filter { !it.isVirtual && it.isExternal && it.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC && it.name != DeskProtocol.KEYBOARD_NAME }
            .filter { !it.supportsSource(InputDevice.SOURCE_MOUSE) && !it.supportsSource(InputDevice.SOURCE_TOUCHPAD) }
            .associateBy { "${it.vendorId}:${it.productId}:${it.name.map { c -> if (c.code > 126) '?' else c }.joinToString("")}" }

    private companion object {
        const val NONE = -1
        const val UP = 0
        const val LIFT_MS = 60L
    }
}

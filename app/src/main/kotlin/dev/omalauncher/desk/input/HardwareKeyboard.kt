package dev.omalauncher.desk.input

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.ViewConfiguration
import dev.omalauncher.wayland.KeyLayout
import dev.omalauncher.wayland.Keys

class HardwareKeyboard(
    private val send: (KeyEvent) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val down = HashMap<Int, Long>()
    private var locks = KeyEvent.META_NUM_LOCK_ON
    private var repeating: KeyEvent? = null

    private val repeat =
        object : Runnable {
            override fun run() {
                val event = KeyEvent.changeTimeRepeat(repeating ?: return, SystemClock.uptimeMillis(), (repeating?.repeatCount ?: 0) + 1)
                repeating = event
                send(event)
                handler.postDelayed(this, ViewConfiguration.getKeyRepeatDelay().toLong())
            }
        }

    fun key(
        device: Int,
        code: Int,
        value: Int,
    ) {
        if (value != UP && value != DOWN) return
        val keyCode = KeyLayout.placed(InputDevice.getDevice(device), Keys.keyCode(code) ?: return)
        val now = SystemClock.uptimeMillis()
        val since = down[code] ?: now
        if (value == UP) down -= code else down[code] = now
        if (value == DOWN && keyCode == KeyEvent.KEYCODE_CAPS_LOCK) locks = locks xor KeyEvent.META_CAPS_LOCK_ON
        if (value == DOWN && keyCode == KeyEvent.KEYCODE_NUM_LOCK) locks = locks xor KeyEvent.META_NUM_LOCK_ON
        val action = if (value == UP) KeyEvent.ACTION_UP else KeyEvent.ACTION_DOWN
        val event = KeyEvent(since, now, action, keyCode, 0, Keys.metaState(down.keys) or locks, device, code, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD)
        if (value == DOWN || repeating?.scanCode == code) stopRepeating()
        send(event)
        if (value == DOWN && !Keys.isModifier(code)) {
            repeating = event
            handler.postDelayed(repeat, ViewConfiguration.getKeyRepeatTimeout().toLong())
        }
    }

    private fun stopRepeating() {
        repeating = null
        handler.removeCallbacks(repeat)
    }

    private companion object {
        const val UP = 0
        const val DOWN = 1
    }
}

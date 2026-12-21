package dev.omalauncher.ui.desk

import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import dev.omalauncher.ui.KeyTarget
import dev.omalauncher.ui.KeyboardBridge
import dev.omalauncher.wayland.Keys

class DeskKeys(
    private val screen: DeskScreen,
    private val keyboard: KeyboardBridge,
) : KeyTarget {
    var active = false
        set(value) {
            if (field == value) return
            field = value
            if (value) attach() else detach()
        }

    fun attach() {
        if (!active) return
        keyboard.target = this
        keyboard.intercept = ::taken
    }

    private fun detach() {
        keyboard.clearLatches()
        if (keyboard.target === this) keyboard.target = null
        keyboard.intercept = null
    }

    private fun taken(
        code: Int,
        pressed: Boolean,
    ): Boolean {
        val event = event(code, pressed) ?: return false
        return screen.ownKey(event) && (pressed || !Keys.isModifier(code))
    }

    override fun key(
        code: Int,
        pressed: Boolean,
    ) {
        screen.top()?.content?.key(event(code, pressed) ?: return)
    }

    override fun typeCodePoint(cp: Int) {
        screen.top()?.content?.text(String(Character.toChars(cp)))
    }

    override fun typeText(text: String) {
        screen.top()?.content?.text(text)
    }

    override fun paste(text: String) {
        screen.top()?.content?.text(text)
    }

    private fun event(
        code: Int,
        pressed: Boolean,
    ): KeyEvent? {
        val now = SystemClock.uptimeMillis()
        val action = if (pressed) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
        return KeyEvent(now, now, action, Keys.keyCode(code) ?: return null, 0, keyboard.metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, code)
    }
}

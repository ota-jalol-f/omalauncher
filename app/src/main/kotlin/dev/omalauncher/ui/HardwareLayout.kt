package dev.omalauncher.ui

import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import dev.omalauncher.wayland.KeyLayout
import dev.omalauncher.wayland.Keys
import dev.omalauncher.widgets.lang.KeyNames

class HardwareLayout {
    private var read: KeyCharacterMap? = null
    private var layout: KeyLayout? = null
    private var accent = 0

    fun layoutOf(event: KeyEvent): KeyLayout? {
        val device = event.device?.takeIf { !it.isVirtual && it.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC } ?: return null
        val map = device.keyCharacterMap
        if (map !== read) {
            read = map
            layout = KeyLayout.of(device).takeIf { it.foreign }
        }
        return layout
    }

    fun text(
        event: KeyEvent,
        layout: KeyLayout?,
    ): String? {
        if (layout == null || event.action != KeyEvent.ACTION_DOWN || event.isCtrlPressed || event.isMetaPressed) return null
        if (event.metaState and KeyEvent.META_ALT_LEFT_ON != 0) return null
        val char = event.unicodeChar
        if (char == 0) return null
        if (char and KeyCharacterMap.COMBINING_ACCENT != 0) {
            accent = char and KeyCharacterMap.COMBINING_ACCENT_MASK
            return ""
        }
        if (accent != 0) {
            val before = accent
            accent = 0
            val joined = KeyCharacterMap.getDeadChar(before, char)
            return if (joined != 0) String(Character.toChars(joined)) else String(Character.toChars(before)) + String(Character.toChars(char))
        }
        val usual = if (char <= 0xffff) KeyNames.forChar(char.toChar()) else null
        if (char < ' '.code || usual == Keys.evdev(event)?.to(event.isShiftPressed)) return null
        return String(Character.toChars(char))
    }
}

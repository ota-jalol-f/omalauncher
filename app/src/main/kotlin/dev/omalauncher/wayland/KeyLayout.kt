package dev.omalauncher.wayland

import android.os.Build
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import dev.omalauncher.widgets.lang.KeyNames

data class KeyLayout(
    val keys: Map<Int, List<Int>>,
) {
    val deep = keys.values.any { it.size > PLAIN_LEVELS }

    private val american = keys.all { (code, levels) -> levels.take(PLAIN_LEVELS).withIndex().all { (level, sym) -> typedAs(sym) == (code to (level == 1)) } }

    val foreign get() = keys.isNotEmpty() && !american

    companion object {
        const val PLAIN_LEVELS = 2
        const val NO_SYMBOL = 0

        private val typing = (2..13) + (16..27) + (30..41) + (43..53)
        private val levels = intArrayOf(0, SHIFT, ALT_GR, SHIFT or ALT_GR)
        private const val SHIFT = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        private const val ALT_GR = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON

        private fun typedAs(sym: Int) = if (sym in 1..0xffff) KeyNames.forChar(sym.toChar()) else null

        private val deadKeys =
            mapOf(
                '`'.code to 0xfe50,
                0x02cb to 0xfe50,
                0x00b4 to 0xfe51,
                '^'.code to 0xfe52,
                0x02c6 to 0xfe52,
                '~'.code to 0xfe53,
                0x02dc to 0xfe53,
                0x00af to 0xfe54,
                0x02d8 to 0xfe55,
                0x02d9 to 0xfe56,
                0x00a8 to 0xfe57,
                0x02da to 0xfe58,
                0x02dd to 0xfe59,
                0x02c7 to 0xfe5a,
                0x00b8 to 0xfe5b,
                0x02db to 0xfe5c,
            )

        fun sym(char: Int): Int {
            if (char and KeyCharacterMap.COMBINING_ACCENT == 0) return char
            val accent = char and KeyCharacterMap.COMBINING_ACCENT_MASK
            return deadKeys[accent] ?: accent
        }

        fun keysym(sym: Int) =
            when {
                sym == NO_SYMBOL -> "NoSymbol"
                sym in 0xfe50..0xfe5c -> "0x%x".format(sym)
                else -> "U%04X".format(sym)
            }

        fun of(char: (code: Int, level: Int) -> Int): KeyLayout {
            val keys = LinkedHashMap<Int, List<Int>>()
            for (code in typing) {
                val syms = levels.indices.map { sym(char(code, it)) }.dropLastWhile { it == NO_SYMBOL }
                if (syms.isNotEmpty()) keys[code] = syms
            }
            return KeyLayout(keys)
        }

        fun of(device: InputDevice): KeyLayout {
            val map = device.keyCharacterMap
            return of { code, level -> Keys.keyCode(code)?.let { map.get(placed(device, it), levels[level]) } ?: 0 }
        }

        fun placed(
            device: InputDevice?,
            keyCode: Int,
        ): Int {
            if (device == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return keyCode
            return device.getKeyCodeForKeyLocation(keyCode).takeIf { it != KeyEvent.KEYCODE_UNKNOWN } ?: keyCode
        }
    }
}

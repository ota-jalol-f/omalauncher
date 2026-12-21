package dev.omalauncher.desk.shell

import java.nio.ByteBuffer
import java.nio.ByteOrder

class PowerKey(
    private val now: () -> Long,
    private val pressed: () -> Unit,
) {
    private var downAt = -1L
    private var lastPress = -1_000L
    private var volumes = 0
    private var combined = false

    @Synchronized
    fun event(raw: ByteArray) {
        val b = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        if (b.getShort(TYPE_AT).toInt() != EV_KEY) return
        key(b.getShort(TYPE_AT + 2).toInt(), b.getInt(TYPE_AT + 4))
    }

    @Synchronized
    fun key(
        code: Int,
        value: Int,
    ) {
        if (code == KEY_VOLUME_DOWN || code == KEY_VOLUME_UP) {
            if (value == 1) volumes++
            if (value == 0) volumes = maxOf(0, volumes - 1)
            if (downAt >= 0 && value == 1) combined = true
            return
        }
        if (code != KEY_POWER) return
        if (value == 1) {
            downAt = now()
            combined = volumes > 0
        }
        if (value != 0 || downAt < 0) return
        val time = now()
        val short = time - downAt < LONG_PRESS_MS
        downAt = -1
        if (!short || combined || time - lastPress < SAME_PRESS_MS) return
        lastPress = time
        pressed()
    }

    companion object {
        const val EVENT_BYTES = 24
        private const val TYPE_AT = 16
        private const val EV_KEY = 1
        const val KEY_VOLUME_DOWN = 114
        const val KEY_VOLUME_UP = 115
        const val KEY_POWER = 116
        const val LONG_PRESS_MS = 500L
        const val SAME_PRESS_MS = 80L
        private val WANTED = Regex("KEY_(POWER|VOLUMEDOWN|VOLUMEUP)\\b")

        fun devices(listing: String): List<String> =
            listing.split("add device ").filter { WANTED.containsMatchIn(it) }.mapNotNull { Regex("/dev/input/\\S+").find(it)?.value }
    }
}

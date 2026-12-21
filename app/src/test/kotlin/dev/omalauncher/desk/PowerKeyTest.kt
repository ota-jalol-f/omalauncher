package dev.omalauncher.desk

import dev.omalauncher.desk.shell.PowerKey
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PowerKeyTest {
    private var time = 1_000L
    private var presses = 0
    private val key = PowerKey({ time }) { presses++ }

    private fun press(ms: Long) {
        key.key(PowerKey.KEY_POWER, 1)
        time += ms
        key.key(PowerKey.KEY_POWER, 0)
        time += 300
    }

    @Test
    fun shortPressesCount() {
        press(90)
        press(90)
        assertEquals(2, presses)
    }

    @Test
    fun longPressIsTheSystems() {
        press(700)
        assertEquals(0, presses)
    }

    @Test
    fun screenshotComboIsNoPress() {
        key.key(PowerKey.KEY_VOLUME_DOWN, 1)
        press(90)
        key.key(PowerKey.KEY_VOLUME_DOWN, 0)
        assertEquals(0, presses)
        press(90)
        assertEquals(1, presses)
    }

    @Test
    fun twoDevicesReportingOnePressCountOnce() {
        press(90)
        time -= 290
        press(20)
        assertEquals(1, presses)
    }

    @Test
    fun readsKernelEvents() {
        for (value in listOf(1, 0)) {
            val b = ByteBuffer.allocate(PowerKey.EVENT_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            b.putShort(16, 1).putShort(18, PowerKey.KEY_POWER.toShort()).putInt(20, value)
            key.event(b.array())
            time += 50
        }
        assertEquals(1, presses)
    }

    @Test
    fun findsTheDevices() {
        val listing =
            """
            add device 1: /dev/input/event5
              name:     "touch"
              events:
                KEY (0001): BTN_TOUCH
            add device 2: /dev/input/event0
              name:     "pmic_pwrkey"
              events:
                KEY (0001): KEY_POWER
            add device 3: /dev/input/event1
              events:
                KEY (0001): KEY_VOLUMEUP
            """.trimIndent()
        assertEquals(listOf("/dev/input/event0", "/dev/input/event1"), PowerKey.devices(listing))
    }
}

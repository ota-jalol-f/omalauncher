package dev.omalauncher.ui

import dev.omalauncher.ui.desk.readRawPicture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ScreenPictureTest {
    private fun raw(
        width: Int,
        height: Int,
        format: Int = 1,
        pixels: Int = width * height * 4,
    ): ByteArray {
        val b = ByteBuffer.allocate(16 + pixels).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(width).putInt(height).putInt(format).putInt(0)
        return b.array()
    }

    @Test
    fun aWholePictureIsRead() {
        val picture = readRawPicture(raw(3, 2).inputStream())!!
        assertEquals(3 to 2, picture.width to picture.height)
        assertEquals(24, picture.pixels.remaining())
    }

    @Test
    fun anythingElseIsNoPicture() {
        assertNull(readRawPicture(ByteArray(0).inputStream()))
        assertNull(readRawPicture(raw(3, 2, pixels = 10).inputStream()))
        assertNull(readRawPicture(raw(3, 2, format = 7).inputStream()))
        assertNull(readRawPicture(raw(0, 2).inputStream()))
    }
}

package dev.omalauncher.desk

import dev.omalauncher.ui.desk.DeskMouse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskMouseTest {
    @Test
    fun slowMovesArePreciseAndFastOnesGrowUpToTheCap() {
        assertTrue(DeskMouse.acceleration(0.01) < 1.0)
        assertEquals(1.0, DeskMouse.acceleration(0.2), 0.0)
        assertTrue(DeskMouse.acceleration(1.0) > 1.5)
        assertEquals(3.0, DeskMouse.acceleration(50.0), 0.0)
    }

    @Test
    fun theCurveNeverDrops() {
        var last = 0.0
        for (i in 0..500) {
            val gain = DeskMouse.acceleration(i / 100.0)
            assertTrue("drops at ${i / 100.0}", gain >= last)
            last = gain
        }
    }
}

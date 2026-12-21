package dev.omalauncher.desk

import dev.omalauncher.ui.desk.DeskLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowFlowTest {
    private fun flow(aspects: List<Float>) = DeskLayout.flow(aspects, 1700, 900, 360, 60, 20, 40)

    @Test
    fun fewWindowsShareOneRowAtFullHeight() {
        val f = flow(listOf(1.6f, 0.5f))
        assertEquals(360, f.height)
        assertEquals(listOf(0..1), f.rows)
        assertEquals(576, f.widths[0])
        assertEquals(270, f.widths[1])
    }

    @Test
    fun manyWindowsShrinkToFit() {
        val f = flow(List(14) { 1.6f })
        assertTrue(f.rows.size * (f.height + 40) + (f.rows.size - 1) * 20 <= 900)
        assertEquals((0..13).toList(), f.rows.flatten())
        for (r in f.rows) assertTrue(r.sumOf { f.widths[it] } + 20 * (r.count() - 1) <= 1700)
    }

    @Test
    fun nothingToShow() {
        assertTrue(flow(emptyList()).rows.isEmpty())
    }
}

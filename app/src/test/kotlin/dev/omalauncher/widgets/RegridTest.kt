package dev.omalauncher.widgets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RegridTest {
    private fun widget(
        name: String,
        minSize: Pair<Int, Int> = 1 to 1,
    ) = WidgetItem(WidgetSpec(File("/w/$name"), name, 1, 0, null, minSize = minSize))

    private fun app(key: String) = Shortcut(key, 1, key)

    private val clock = widget("clock.owl")
    private val notes = widget("notes.owl", minSize = 2 to 1)
    private val firefox = app("app:firefox")
    private val mail = app("app:mail")
    private val page = listOf(clock, notes, firefox, mail)

    private val whole =
        mapOf(
            clock.key to Cell(0, 0, 3, 2),
            notes.key to Cell(3, 0, 3, 2),
            firefox.key to Cell(0, 2, 1, 1),
            mail.key to Cell(5, 2, 1, 1),
        )

    private fun regrid(
        cells: Map<String, Cell>,
        fromSubgrid: Int,
        toSubgrid: Int,
        from: Int = 6,
        to: Int = from,
    ) = regridCells(cells, listOf(page), from, to, fromSubgrid, toSubgrid)

    private fun assertApart(cells: Map<String, Cell>, subgrid: Int) {
        val shown = page.mapNotNull { item -> cells[item.key]?.asTile(item.resizable, subgrid) }
        for (i in shown.indices) for (j in i + 1 until shown.size) assertFalse("${shown[i]} ${shown[j]}", shown[i].overlaps(shown[j]))
    }

    @Test fun oneToThreeAndBackIsExact() {
        val fine = regrid(whole, 1, 3)
        assertEquals(Cell(0, 0, 9, 6), fine[clock.key])
        assertEquals(Cell(15, 6, 3, 3), fine[mail.key])
        assertEquals(whole, regrid(fine, 3, 1))
    }

    @Test fun threeToOneRoundsWithoutLosingTiles() {
        val fine =
            mapOf(
                clock.key to Cell(0, 0, 4, 5),
                notes.key to Cell(4, 0, 7, 5),
                firefox.key to Cell(0, 6, 3, 3),
                mail.key to Cell(15, 6, 3, 3),
            )
        val coarse = regrid(fine, 3, 1)
        assertEquals(page.map { it.key }.toSet(), coarse.keys)
        assertEquals(Cell(0, 0, 1, 2), coarse[clock.key])
        assertEquals(Cell(1, 0, 3, 2), coarse[notes.key])
        assertEquals(Cell(0, 2, 1, 1), coarse[firefox.key])
        assertApart(coarse, 1)
    }

    @Test fun twoToFiveKeepsAppsOnWholeCells() {
        val half = regrid(whole, 1, 2)
        val fifths = regrid(half, 2, 5)
        assertEquals(regrid(whole, 1, 5), fifths)
        for (key in listOf(firefox.key, mail.key)) {
            val c = fifths.getValue(key)
            assertTrue("$c", c.x % 5 == 0 && c.y % 5 == 0 && c.w == 5 && c.h == 5)
        }
        assertApart(fifths, 5)
    }

    @Test fun aTileThatWouldOverlapLosesItsCellForTheFirstFreeSpot() {
        val coarse = regrid(mapOf(clock.key to Cell(0, 0, 1, 1), notes.key to Cell(1, 0, 6, 1)), 3, 1)
        assertEquals(mapOf(notes.key to Cell(0, 0, 2, 1)), coarse)
    }

    @Test fun theLargerTileKeepsItsCellWhicheverComesFirst() {
        val cells = mapOf(clock.key to Cell(4, 0, 1, 3), notes.key to Cell(0, 0, 5, 3))
        val expected = mapOf(notes.key to Cell(0, 0, 2, 1))
        assertEquals(expected, regridCells(cells, listOf(listOf(clock, notes)), 6, 6, 3, 1))
        assertEquals(expected, regridCells(cells, listOf(listOf(notes, clock)), 6, 6, 3, 1))
    }

    @Test fun columnsAndSubgridTogether() {
        val coarse = regrid(whole, 1, 3, from = 6, to = 4)
        assertEquals(Cell(0, 0, 6, 6), coarse[clock.key])
        assertEquals(Cell(6, 0, 6, 6), coarse[notes.key])
        assertEquals(Cell(9, 6, 3, 3), coarse[mail.key])
        assertApart(coarse, 3)
    }

    @Test fun nothingChangesWithoutAChange() {
        assertEquals(whole, regrid(whole, 1, 1))
        assertEquals(regrid(whole, 1, 3), regrid(regrid(whole, 1, 3), 3, 3))
    }
}

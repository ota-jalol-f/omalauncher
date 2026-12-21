package dev.omalauncher.widgets

import org.junit.Assert.assertEquals
import org.junit.Test

class CellTest {
    @Test fun rescalesOntoFewerColumnsAndBack() {
        val row = (0 until 6).map { Cell(it, 0, 1, 1) }
        assertEquals(listOf(0, 0, 1, 2, 3, 4), row.map { it.rescaled(6, 5).x })
        assertEquals(listOf(0, 0, 1, 2, 3, 4), row.map { it.rescaled(6, 5).rescaled(5, 6).x })
        assertEquals(Cell(2, 3, 2, 2), Cell(3, 3, 3, 2).rescaled(6, 5).rescaled(5, 6))
        assertEquals(Cell(0, 0, 6, 2), Cell(0, 0, 6, 2).rescaled(6, 4).rescaled(4, 6))
        assertEquals(Cell(4, 1, 2, 1), Cell(4, 1, 2, 1).rescaled(6, 6))
    }

    @Test fun keepsAWidgetAsWideAsItsMinimum() {
        assertEquals(Cell(2, 0, 2, 3), Cell(3, 0, 3, 3).rescaled(6, 4))
        assertEquals(Cell(1, 0, 3, 3), Cell(3, 0, 3, 3).rescaled(6, 4, minWidth = 3))
        assertEquals(Cell(0, 0, 4, 2), Cell(1, 0, 5, 2).rescaled(6, 4, minWidth = 5))
    }

    @Test fun aCellPastItsOwnColumnsEndsUpAtTheNewEdge() {
        assertEquals(Cell(11, 0, 1, 1), Cell(8, 0, 1, 1).rescaled(6, 12))
        assertEquals(Cell(3, 0, 1, 2), Cell(7, 0, 2, 2).rescaled(6, 4))
        assertEquals(Cell(9, 0, 3, 1), Cell(6, 0, 1, 1).rescaled(6, 12, minWidth = 3))
    }

    @Test fun aFinerSubgridScalesEveryCellExactlyAndBack() {
        val widget = Cell(1, 2, 3, 4)
        assertEquals(Cell(3, 6, 9, 12), widget.regridded(6, 6, 1, 3, whole = false))
        assertEquals(widget, widget.regridded(6, 6, 1, 3, whole = false).regridded(6, 6, 3, 1, whole = false))
        assertEquals(Cell(12, 3, 3, 3), Cell(4, 1, 0, 0).regridded(6, 6, 1, 3, whole = true))
        assertEquals(Cell(4, 1, 1, 1), Cell(12, 3, 3, 3).regridded(6, 6, 3, 1, whole = true))
    }

    @Test fun aCoarserSubgridRoundsAWidgetsEdgesSoNeighboursStayApart() {
        val left = Cell(0, 0, 4, 2)
        val right = Cell(4, 0, 5, 2)
        val below = Cell(0, 2, 2, 1)
        val coarse = listOf(left, right, below).map { it.regridded(6, 6, 3, 1, whole = false) }
        assertEquals(listOf(Cell(0, 0, 1, 1), Cell(1, 0, 2, 1), Cell(0, 1, 1, 1)), coarse)
        for (i in coarse.indices) for (j in i + 1 until coarse.size) assertEquals(false, coarse[i].overlaps(coarse[j]))
    }

    @Test fun twoToFiveRoundsHalvesUpAndKeepsAppsOnWholeCells() {
        assertEquals(Cell(3, 0, 5, 8), Cell(1, 0, 2, 3).regridded(6, 6, 2, 5, whole = false))
        assertEquals(Cell(10, 5, 5, 5), Cell(5, 3, 2, 2).regridded(6, 6, 2, 5, whole = true))
    }

    @Test fun aSliverStaysOneFineCell() {
        assertEquals(Cell(1, 0, 1, 1), Cell(4, 0, 1, 1).regridded(6, 6, 3, 1, whole = false))
    }

    @Test fun columnsAndSubgridChangeTogether() {
        assertEquals(Cell(6, 0, 6, 9), Cell(3, 0, 3, 3).regridded(6, 4, 1, 3, whole = false))
        assertEquals(Cell(6, 3, 3, 3), Cell(9, 3, 3, 3).regridded(6, 4, 3, 3, whole = true))
    }

    @Test fun keepsAMinimumWidthInWholeCells() {
        assertEquals(Cell(0, 0, 9, 3), Cell(0, 0, 9, 3).regridded(6, 4, 3, 3, whole = false, minWidth = 3))
        assertEquals(Cell(3, 0, 9, 3), Cell(9, 0, 9, 3).regridded(6, 4, 3, 3, whole = false, minWidth = 3))
    }

    @Test fun anAppShowsAsOneWholeCell() {
        assertEquals(Cell(3, 6, 3, 3), Cell(4, 7, 1, 1).asTile(resizable = false, subgrid = 3))
        assertEquals(Cell(4, 7, 1, 1), Cell(4, 7, 1, 1).asTile(resizable = true, subgrid = 3))
        assertEquals(Cell(4, 7, 1, 1), Cell(4, 7, 2, 2).asTile(resizable = false, subgrid = 1))
    }

    @Test fun wholeCellsRoundFineOnes() {
        assertEquals(listOf(1, 1, 1, 1, 2, 2, 2), (1..7).map { wholeCellsOf(it, 3) })
        assertEquals(listOf(1, 2, 3), (1..3).map { wholeCellsOf(it, 1) })
        assertEquals(listOf(1, 1, 2, 2), (1..4).map { wholeCellsOf(it, 2) })
    }
}

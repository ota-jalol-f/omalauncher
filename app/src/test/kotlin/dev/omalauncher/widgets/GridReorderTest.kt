package dev.omalauncher.widgets

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GridReorderTest {
    private fun valid(original: Map<String, Cell>, target: Cell, result: Map<String, Cell>?, cols: Int, rows: Int) {
        assertNotNull(result)
        val plan = result!!
        assertEquals(original.keys, plan.keys)
        plan.forEach { (key, c) ->
            assertEquals(original.getValue(key).w, c.w)
            assertEquals(original.getValue(key).h, c.h)
            assertTrue(c.x >= 0 && c.y >= 0 && c.right <= cols && c.bottom <= rows)
            assertFalse(c.overlaps(target))
            assertFalse(plan.any { (other, cell) -> other != key && cell.overlaps(c) })
        }
    }

    @Test fun emptySpaceKeepsNeighbours() {
        val cells = mapOf("a" to Cell(0, 0, 2, 2))
        assertEquals(cells, reorderCells(cells, Cell(2, 0, 2, 2), 6, 4))
    }

    @Test fun fullRowShiftsForwardAndBackward() {
        val forward = (1..5).associate { "$it" to Cell(it, 0, 1, 1) }
        val shifted = reorderCells(forward, Cell(5, 0, 1, 1), 6, 1, before = true)
        valid(forward, Cell(5, 0, 1, 1), shifted, 6, 1)
        (1..5).forEach { assertEquals(Cell(it - 1, 0, 1, 1), shifted!!["$it"]) }
        val backward = (0..4).associate { "$it" to Cell(it, 0, 1, 1) }
        val reversed = reorderCells(backward, Cell(0, 0, 1, 1), 6, 1)
        valid(backward, Cell(0, 0, 1, 1), reversed, 6, 1)
        (0..4).forEach { assertEquals(Cell(it + 1, 0, 1, 1), reversed!!["$it"]) }
    }

    @Test fun fullPagePreservesMixedWidgetSizes() {
        val cells = mapOf("wide" to Cell(2, 0, 4, 2), "small" to Cell(0, 2, 2, 2), "bottom" to Cell(2, 2, 4, 2))
        val target = Cell(0, 2, 2, 2)
        valid(cells, target, reorderCells(cells, target, 6, 4, before = true), 6, 4)
    }

    @Test fun noRoomAndInvalidTargetsAreRejected() {
        val cells = mapOf("full" to Cell(0, 0, 6, 4))
        assertNull(reorderCells(cells, Cell(0, 0, 1, 1), 6, 4))
        assertNull(reorderCells(emptyMap(), Cell(5, 0, 2, 1), 6, 4))
    }

    @Test fun previewDoesNotMutateSavedCells() {
        val cells = linkedMapOf("a" to Cell(0, 0, 3, 2), "b" to Cell(3, 0, 3, 2))
        val saved = cells.toMap()
        val target = Cell(0, 0, 3, 2)
        val first = reorderCells(cells, target, 6, 4)
        valid(cells, target, first, 6, 4)
        assertEquals(saved, cells)
        assertEquals(first, reorderCells(cells, target, 6, 4))
    }

    @Test fun everyPositionOnFullGridCanBeReordered() {
        for (from in 0 until 24) for (to in 0 until 24) {
            val cells = (0 until 24).filter { it != from }.associate { "$it" to Cell(it % 6, it / 6, 1, 1) }
            val target = Cell(to % 6, to / 6, 1, 1)
            valid(cells, target, reorderCells(cells, target, 6, 4, before = to > from), 6, 4)
        }
    }

    @Test fun crossPageDropOnlyMovesDestinationNeighbours() {
        val cells = mapOf("a" to Cell(0, 0, 3, 2), "b" to Cell(3, 0, 3, 2))
        val target = Cell(0, 0, 3, 2)
        valid(cells, target, reorderCells(cells, target, 6, 4), 6, 4)
        assertEquals(Cell(3, 0, 3, 2), reorderCells(cells, target, 6, 4)!!["b"])
    }

    @Test fun aWholeCellTileMovesOnlyToWholeCells() {
        val cells = mapOf("app" to Cell(3, 0, 3, 3), "w" to Cell(6, 0, 4, 3))
        val plan = reorderCells(cells, Cell(2, 0, 4, 3), 18, 6) { if (it == "app") 3 else 1 }
        valid(cells, Cell(2, 0, 4, 3), plan, 18, 6)
        val app = plan!!.getValue("app")
        assertEquals(0, app.x % 3)
        assertEquals(0, app.y % 3)
    }

    @Test fun candidatesComeNearestFirstAsASortedListWould() {
        for ((cols, rows) in listOf(6 to 4, 45 to 30)) for (step in listOf(1, 5)) for (before in listOf(false, true)) {
            for (original in listOf(Cell(0, 0, 1, 1), Cell(20, 10, 5, 5), Cell(cols - 5, rows - 5, 5, 5), Cell(3, 2, 3, 2))) {
                if (original.x < 0 || original.y < 0 || original.right > cols || original.bottom > rows) continue
                val sorted =
                    (0..rows - original.h step step).flatMap { y -> (0..cols - original.w step step).map { x -> original.copy(x = x, y = y) } }.sortedWith(
                        compareBy<Cell>(
                            { if ((it.y * cols + it.x < original.y * cols + original.x) == before) 0 else 1 },
                            { abs(it.x - original.x) + abs(it.y - original.y) },
                            { it.y * cols + it.x },
                        ),
                    )
                assertEquals("$original $cols $step $before", sorted, nearestCells(original, cols, rows, before, step).toList())
            }
        }
    }

    @Test fun nineColumnsOnASubgridOfFiveReplan() {
        val cells = HashMap<String, Cell>()
        for (row in 0 until 6) for (col in 0 until 9) if (row != 2) cells["app$row$col"] = Cell(col * 5, row * 5, 5, 5)
        cells["w"] = Cell(0, 10, 13, 5)
        val target = Cell(2, 0, 7, 8)
        val plan = reorderCells(cells, target, 45, 35) { if (it.startsWith("app")) 5 else 1 }
        valid(cells, target, plan, 45, 35)
        plan!!.forEach { (key, c) -> if (key.startsWith("app")) assertTrue("$c", c.x % 5 == 0 && c.y % 5 == 0) }
    }
}

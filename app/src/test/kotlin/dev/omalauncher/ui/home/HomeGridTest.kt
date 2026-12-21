package dev.omalauncher.ui.home

import androidx.compose.ui.geometry.Offset
import dev.omalauncher.widgets.Cell
import dev.omalauncher.widgets.Shortcut
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeGridTest {
    private val pad = GridPad(10, 20, 10, 30)
    private val app = Shortcut("app:a", 1, "a")

    private fun grid(
        sub: Int,
        turned: Boolean = false,
        used: Int = 0,
    ) = Grid(1090, 2050, 10, pad, 6, sub, turned, used = used)

    @Test fun aSubgridSplitsCellsWithoutChangingThem() {
        val whole = grid(1)
        val fine = grid(3)
        assertEquals(whole.rows * 3, fine.rows)
        assertEquals(18, fine.cols)
        assertEquals(whole.cellW, fine.cellW)
        assertEquals(whole.rect(Cell(2, 1, 1, 1)), fine.rect(Cell(6, 3, 3, 3)))
        assertEquals(whole.rect(Cell(0, 0, 6, 2)), fine.rect(Cell(0, 0, 18, 6)))
        val turnedWhole = grid(1, turned = true)
        val turnedFine = grid(3, turned = true)
        assertEquals(turnedWhole.rect(Cell(2, 1, 1, 1)), turnedFine.rect(Cell(6, 3, 3, 3)))
    }

    @Test fun rowsInUseCountInWholeRows() {
        val rows = grid(3).wholeRows
        assertEquals(rows + 1, grid(3, used = rows * 3 + 1).wholeRows)
        assertEquals(rows, grid(3, used = rows * 3).wholeRows)
    }

    @Test fun anAppSnapsToWholeCellsAndAWidgetToFineOnes() {
        val g = grid(3)
        assertEquals(Cell(3, 6, 3, 3), g.fit(Cell(4, 7, 1, 1), app))
        assertEquals(Cell(15, 0, 3, 3), g.fit(Cell(17, 0, 3, 3), app))
        val p = Offset(10 + g.unitW * 4.2f, 20 + g.unitH * 7.4f)
        assertEquals(4, g.colLine(p))
        assertEquals(7, g.rowLine(p))
        assertEquals(3, g.colLine(p, g.step(app)))
        assertEquals(6, g.rowLine(p, g.step(app)))
        assertEquals(18, g.colLine(Offset(5000f, 0f), 3))
    }
}

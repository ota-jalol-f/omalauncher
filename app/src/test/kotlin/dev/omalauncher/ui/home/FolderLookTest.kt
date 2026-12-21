package dev.omalauncher.ui.home

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderLookTest {
    private fun geometry(
        count: Int,
        cell: Float = 200f,
        gap: Int = 0,
        width: Int = 1000,
        height: Int = 2000,
        area: IntRect = IntRect(0, 0, width, height),
        columns: Int = 0,
        anchor: IntRect? = null,
        titled: Boolean = true,
        bare: Boolean = false,
        labels: Boolean? = null,
    ) = FolderGeometry(width, height, area, cell, cell, gap, count, Density(1f), columns, anchor, titled, bare, labels)

    @Test fun anchoredFolderGrowsFromItsIconAndStaysOnScreen() {
        val area = IntRect(0, 80, 1000, 1700)
        val centered = geometry(4, area = area)
        assertEquals(500, centered.panel.center.x)
        val icon = IntRect(800, 1500, 1000, 1700)
        val anchored = geometry(4, area = area, anchor = icon)
        assertTrue(anchored.panel.right <= 1000 - 16)
        assertTrue(anchored.panel.bottom <= area.bottom)
        assertEquals(centered.panel.width, anchored.panel.width)
        val middle = IntRect(400, 900, 600, 1100)
        assertEquals(500, geometry(4, area = area, anchor = middle).panel.center.x)
    }

    @Test fun anOpenFolderStaysOffTheBars() {
        val area = IntRect(0, 100, 1000, 1600)
        val top = geometry(4, area = area, anchor = IntRect(0, 100, 200, 300))
        assertTrue(top.panel.top >= area.top)
        for (anchor in listOf(null, IntRect(800, 1400, 1000, 1600))) {
            val tall = geometry(40, area = area, anchor = anchor)
            assertTrue(tall.panel.top >= area.top)
            assertTrue(tall.panel.bottom <= area.bottom)
        }
    }

    @Test fun aFolderThatFitsStaysCenteredOnTheScreen() {
        val small = geometry(4, area = IntRect(0, 100, 1000, 1600))
        assertEquals(geometry(4).panel, small.panel)
        assertEquals(1000, small.panel.left + small.panel.right)
        assertEquals(2000, small.panel.top + small.panel.bottom)
    }

    @Test fun untitledFolderHasNoHeaderBand() {
        val titled = geometry(4)
        val untitled = geometry(4, titled = false)
        assertEquals(36, titled.panel.height - untitled.panel.height)
        assertEquals(untitled.panel.top + 12, untitled.app(0).top)
    }

    @Test fun folderAppsKeepHomesIconSizeButSitCloser() {
        val home = 200f
        val gap = 10
        val homeIcon = tileIconSize((home - gap - 8).dp, (home - gap - 8).dp, label = true, full = true)
        for (labels in listOf(false, true)) {
            val g = geometry(4, cell = home, gap = gap, bare = true, labels = labels)
            val app = g.app(0)
            assertEquals(homeIcon.value, tileIconSize((app.width - 8).dp, (app.height - 8).dp, g.showsLabels, full = true).value, 1f)
            assertTrue(g.app(1).left - app.left < home)
        }
    }

    @Test fun aSquashedFolderNeverDrawsANegativeIcon() {
        assertEquals(0f, tileIconSize(40.dp, 10.dp, label = true, full = false).value, 0f)
        val g = geometry(60, cell = 200f, area = IntRect(0, 0, 1000, 400), height = 400, labels = true)
        val app = g.app(0)
        assertTrue(tileIconSize((app.width - 8).dp, (app.height - 8).dp, g.showsLabels, full = false).value >= 0f)
    }

    @Test fun columnsFollowTheSettingButNotPastTheApps() {
        assertEquals(2, geometry(4, cell = 100f).cols)
        assertEquals(3, geometry(6, cell = 100f, columns = 3).cols)
        assertEquals(2, geometry(2, cell = 100f, columns = 5).cols)
    }

    @Test fun theClosedFolderShowsTheOpenFoldersTopLeftCorner() {
        for ((count, cols) in listOf(1 to 2, 2 to 2, 3 to 2, 4 to 2, 7 to 3, 12 to 4, 12 to 5)) {
            val expected = listOf(listOf(0, 1), listOf(cols, cols + 1)).map { row -> row.filter { it < count && it % cols < 2 } }.filter { it.isNotEmpty() }
            assertEquals("$count apps in $cols columns", expected, folderPreview(count, cols))
        }
        assertEquals(listOf(listOf(0), listOf(1)), folderPreview(3, 1))
    }

    @Test fun smallFoldersKeepTheirSquareShape() {
        for ((count, cols) in listOf(1 to 2, 3 to 2, 4 to 2, 5 to 3, 9 to 3, 10 to 4, 16 to 4)) assertEquals("$count apps", cols, geometry(count).cols)
    }

    @Test fun aBigFolderTakesMoreColumnsBeforeItShrinksItsApps() {
        val area = IntRect(0, 100, 1000, 1800)
        val auto = geometry(50, cell = 160f, area = area)
        val four = geometry(50, cell = 160f, area = area, columns = 4)
        assertTrue(auto.cols > 4)
        assertTrue(auto.app(0).width > four.app(0).width)
        assertTrue(auto.panel.top >= area.top && auto.panel.bottom <= area.bottom)
        assertEquals(4, four.cols)
    }

    @Test fun moreColumnsAreTakenOnlyWhileTheyMakeAppsBigger() {
        val roomy = geometry(20, cell = 100f)
        assertEquals(4, roomy.cols)
        for (count in 17..200) {
            val g = geometry(count, cell = 160f, area = IntRect(0, 100, 1000, 1800))
            val one = geometry(count, cell = 160f, area = IntRect(0, 100, 1000, 1800), columns = (g.cols - 1).coerceAtLeast(1))
            assertTrue("$count apps", g.cols <= 4 || g.app(0).width >= one.app(0).width)
        }
    }

    @Test fun anyNumberOfAppsFitsOnScreen() {
        for (count in listOf(1, 7, 64, 500, 5000)) {
            for (area in listOf(IntRect(0, 0, 1000, 2000), IntRect(0, 0, 1000, 120), IntRect(0, 0, 60, 60))) {
                val g = geometry(count, cell = 200f, gap = 24, area = area, height = maxOf(area.bottom, 60), width = maxOf(area.right, 60))
                for (i in listOf(0, count - 1)) {
                    val app = g.app(i)
                    assertTrue("$count apps in $area: $app", app.width >= 0 && app.height >= 0)
                    assertTrue("$count apps in $area: $app outside ${g.panel}", app.left >= g.panel.left && app.right <= g.panel.right && app.bottom <= g.panel.bottom)
                }
            }
        }
    }
}

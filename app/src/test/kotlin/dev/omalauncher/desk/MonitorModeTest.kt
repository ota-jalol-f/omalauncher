package dev.omalauncher.desk

import dev.omalauncher.ui.desk.DeskLayout
import dev.omalauncher.ui.desk.MonitorMode
import org.junit.Assert.assertEquals
import org.junit.Test

class MonitorModeTest {
    private val supported = listOf("1920x1080", "1280x720")

    @Test fun theMonitorsOwnSizeIsNamedInsteadOfReset() = assertEquals("1920x1080", MonitorMode.sizeOf("", "1920x1080", supported))

    @Test fun aChosenSizeIsUsed() = assertEquals("1280x720", MonitorMode.sizeOf("1280x720", "1920x1080", supported))

    @Test fun aSizeFromAnotherMonitorIsNot() = assertEquals("1920x1080", MonitorMode.sizeOf("3840x2160", "1920x1080", supported))

    @Test fun windowsKeepTheirPlaceWhenTheResolutionChangesAndComesBack() {
        for (edge in listOf(0, 232, 960, 1384, 1920)) {
            val small = DeskLayout.moved(edge, 0, 1920, 0, 1280)
            assertEquals(edge.toFloat() * 2 / 3, small.toFloat(), 1f)
            assertEquals(edge.toFloat(), DeskLayout.moved(small, 0, 1280, 0, 1920).toFloat(), 1f)
        }
    }
}

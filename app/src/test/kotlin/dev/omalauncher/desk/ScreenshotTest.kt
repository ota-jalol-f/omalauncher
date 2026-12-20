package dev.omalauncher.desk

import dev.omalauncher.desk.shell.Screenshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScreenshotTest {
    private val listing = "Display 4630946 (HWC display 0): port=0\nVirtual display 11529215046312967220\n"

    @Test
    fun aRealMonitorIsNamedByItsOwnId() = assertEquals("4619827259835644672", Screenshot.physicalId("local:4619827259835644672", listing))

    @Test
    fun anOverlayIsTheVirtualOne() {
        assertEquals("11529215046312967220", Screenshot.physicalId("overlay:1", listing))
        assertNull(Screenshot.physicalId("overlay:1", "Display 1"))
    }
}

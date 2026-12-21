package dev.omalauncher.desk

import dev.omalauncher.ui.desk.DeskLayout
import org.junit.Assert.assertEquals
import org.junit.Test

class DockOrderTest {
    private val pinned = listOf("files", "chrome", "gone", "terminal", "settings")

    private fun moved(
        key: String,
        index: Int,
    ) = DeskLayout.reordered(pinned, pinned - "gone" - key, key, index)

    @Test fun anIconGoesWhereItIsDropped() = assertEquals(listOf("files", "chrome", "gone", "settings", "terminal"), moved("settings", 2))

    @Test fun anIconGoesFirst() = assertEquals(listOf("terminal", "files", "chrome", "gone", "settings"), moved("terminal", 0))

    @Test fun anIconGoesLastAndTheHiddenOneKeepsItsPlace() = assertEquals(listOf("chrome", "gone", "terminal", "settings", "files"), moved("files", 3))

    @Test fun aRunningAppIsPinnedWhereItIsDropped() = assertEquals(listOf("files", "telegram", "chrome", "gone", "terminal", "settings"), moved("telegram", 1))

    @Test fun theFirstPinnedApp() = assertEquals(listOf("files"), DeskLayout.reordered(emptyList(), emptyList(), "files", 0))
}

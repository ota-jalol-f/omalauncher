package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class DeviceListTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun listsWhatProgramsLookFor() {
        DeviceList(temp.root).write("video10")
        val names = temp.root.list().orEmpty().toSet()
        assertTrue(names.containsAll(setOf("null", "urandom", "pts", "dri", "fd", "video10")))
        assertEquals("/proc/self/fd", Files.readSymbolicLink(File(temp.root, "fd").toPath()).toString())
    }

    @Test fun aSecondStartLeavesWhatIsThere() {
        File(temp.root, "video10").writeText("x")
        repeat(2) { DeviceList(temp.root).write("video10") }
        assertEquals("x", File(temp.root, "video10").readText())
    }
}

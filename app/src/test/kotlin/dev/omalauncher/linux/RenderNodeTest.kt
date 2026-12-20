package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class RenderNodeTest {
    @get:Rule val temp = TemporaryFolder()

    private fun binds(
        gpu: File,
        mesa: File = temp.root,
    ) = RenderNode(File(temp.root, "gpu"), mesa, gpu).binds { it.path }

    @Test fun withoutAnAdrenoNothingIsBound() = assertEquals(emptyList<String>(), binds(File(temp.root, "missing")))

    @Test fun withoutAMesaThatKnowsTheGpuNothingIsBound() = assertEquals(emptyList<String>(), binds(temp.newFile("kgsl"), File(temp.root, "missing")))

    @Test fun noBoundGuestPathHasAColon() {
        val specs = binds(temp.newFile("kgsl")).filterNot { it == "-b" || it == "-B" }
        assertTrue(specs.size == 5 && specs.all { it.count { c -> c == ':' } == 1 })
    }

    @Test fun everyNameOfTheGpuLeadsToTheSameDevice() {
        binds(temp.newFile("kgsl"))
        val tree = File(temp.root, "gpu")
        val byNumber = Files.readSymbolicLink(File(tree, "sys/dev/char/226:128").toPath()).toString()
        assertEquals(byNumber, Files.readSymbolicLink(File(tree, "sys/class/drm/renderD128").toPath()).toString())
        assertEquals("226:128\n", File(tree, "$byNumber/dev").readText())
        assertTrue("PCI_SLOT_NAME=0000:00:00.0" in File(tree, byNumber).parentFile!!.parentFile!!.resolve("uevent").readText())
    }

    @Test fun aSecondStartKeepsTheSameFiles() {
        val gpu = temp.newFile("kgsl")
        assertEquals(binds(gpu), binds(gpu))
    }
}

package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class LinkChainsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val root by lazy { tmp.newFolder("arch").canonicalFile }
    private val store by lazy { File(root, "var/lib/proot/l2s").apply { mkdirs() } }
    private val burrowStore by lazy { File(root, ".l2s").apply { mkdirs() } }

    private fun gather() = LinkChains.of(root, store, burrowStore).gather()

    private fun link(
        at: File,
        to: File,
    ) = Files.createSymbolicLink(at.toPath(), to.toPath())

    private fun chain(
        dir: File,
        name: String,
        links: List<File>,
    ): File {
        val middle = File(dir, ".l2s.${name}0001")
        val file = File(dir, ".l2s.${name}0001.%04d".format(links.size)).apply { writeText(name) }
        link(middle, file)
        links.forEach { link(it, middle) }
        return middle
    }

    @Test
    fun aChainWithOneNameIsAPlainFileAgain() {
        val dir = File(root, "repo").apply { mkdirs() }
        val name = File(dir, "object")
        chain(dir, "tmp_obj", listOf(name))
        assertEquals("1 made plain files again, 0 moved to the store, 0 left as they were", gather().toString())
        assertFalse(Files.isSymbolicLink(name.toPath()))
        assertEquals("tmp_obj", name.readText())
        assertEquals(listOf("object"), dir.list()!!.toList())
    }

    @Test
    fun aChainWithMoreNamesMovesToTheStoreAndStaysOneFile() {
        val dir = File(root, "usr/bin").apply { mkdirs() }
        val names = listOf(File(dir, "perl"), File(dir, "perl5"))
        chain(dir, "perl", names)
        assertEquals(1, gather().moved)
        assertEquals(listOf("perl", "perl5"), dir.list()!!.sorted())
        val middles = names.map { Files.readSymbolicLink(it.toPath()) }.toSet()
        assertEquals(1, middles.size)
        val file = Files.readSymbolicLink(middles.single())
        assertTrue(file.startsWith(store.toPath()))
        assertTrue(file.toString().endsWith(".0002"))
        assertEquals("perl", names[1].readText())
    }

    @Test
    fun chainsInAStoreAndOrdinaryLinksAreLeftAlone() {
        val dir = File(root, "home").apply { mkdirs() }
        chain(store, "kept", listOf(File(dir, "a"), File(dir, "b")))
        chain(burrowStore, "own", listOf(File(dir, "c")))
        link(File(dir, "plain"), File(root, "etc"))
        assertEquals("0 made plain files again, 0 moved to the store, 0 left as they were", gather().toString())
        assertEquals("kept", File(dir, "a").readText())
        assertEquals("own", File(dir, "c").readText())
    }

    @Test
    fun aBrokenChainIsLeftAndASecondRunFindsNothing() {
        val dir = File(root, "d").apply { mkdirs() }
        link(File(dir, "lost"), File(dir, ".l2s.lost0001"))
        chain(dir, "x", listOf(File(dir, "x"), File(dir, "y")))
        assertEquals("0 made plain files again, 1 moved to the store, 1 left as they were", gather().toString())
        assertEquals(0, gather().moved)
    }
}

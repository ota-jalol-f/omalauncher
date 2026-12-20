package dev.omalauncher.linux

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class LinuxAccountTest {
    @get:Rule val folder = TemporaryFolder()

    @After fun open() {
        rootfs.setWritable(true, true)
    }

    private val rootfs get() = folder.root

    private fun etc(name: String) = File(rootfs, "etc/$name")

    private fun archImage() {
        File(rootfs, "etc").mkdirs()
        etc("passwd").writeText("root:x:0:0::/root:/usr/bin/bash\nhttp:x:33:33::/srv/http:/usr/bin/nologin\nalarm:x:1000:1000::/home/alarm:/bin/bash\n")
        etc("group").writeText("root:x:0:root\nhttp:x:33:\nwheel:x:998:alarm\naudio:x:996:\nalarm:x:1000:\n")
        etc("shadow").writeText("root:abc:1::::::\nalarm:def:1::::::\n")
        etc("gshadow").writeText("root:::root\nwheel:!*::alarm\nalarm:!::\n")
        File(rootfs, "home/alarm").mkdirs()
        File(rootfs, "root/.claude/projects/-root--config").mkdirs()
        File(rootfs, "root/notes.txt").writeText("mine")
        rootfs.setWritable(false, true)
    }

    @Test fun theImagesUserTakesThePhonesName() {
        archImage()
        LinuxAccount(rootfs).create("xiaomi")
        val again = LinuxAccount(rootfs)
        assertEquals("xiaomi", again.name)
        assertEquals("/home/xiaomi", again.home)
        assertEquals("1000:1000,1000,998", again.ids)
        assertTrue("xiaomi:x:1000:1000::/home/xiaomi:/bin/bash" in etc("passwd").readLines())
        assertTrue("xiaomi:def:1::::::" in etc("shadow").readLines())
        assertFalse("alarm" in listOf("passwd", "group", "shadow", "gshadow").joinToString { etc(it).readText() })
    }

    @Test fun rootsFilesBecomeTheUsersAndTheOldPathStillLeadsThere() {
        archImage()
        LinuxAccount(rootfs).create("xiaomi")
        assertEquals("mine", File(rootfs, "home/xiaomi/notes.txt").readText())
        assertEquals("mine", File(rootfs, "root/notes.txt").readText())
        assertEquals("home/xiaomi", Files.readSymbolicLink(File(rootfs, "root").toPath()).toString())
        assertTrue(File(rootfs, "root/.claude/projects/-home-xiaomi--config").isDirectory)
    }

    @Test fun aNewNameMovesTheHomeAgain() {
        archImage()
        LinuxAccount(rootfs).create("xiaomi")
        val account = LinuxAccount(rootfs)
        account.create("anna")
        assertEquals("anna", account.name)
        assertEquals("mine", File(rootfs, "home/anna/notes.txt").readText())
        assertEquals("mine", File(rootfs, "home/xiaomi/notes.txt").readText())
        assertEquals("mine", File(rootfs, "root/notes.txt").readText())
        assertTrue("anna ALL=(ALL:ALL) NOPASSWD: ALL" in File(rootfs, "etc/sudoers.d/10-omalauncher").readText())
    }

    @Test fun aNameASystemAccountHasGetsANumber() {
        archImage()
        LinuxAccount(rootfs).run {
            create("http")
            assertEquals("http2", name)
        }
    }

    @Test fun anImageWithoutAUserGetsOne() {
        archImage()
        etc("passwd").writeText("root:x:0:0::/root:/usr/bin/bash\n")
        etc("group").writeText("root:x:0:root\nwheel:x:998:\n")
        LinuxAccount(rootfs).run {
            create("pixel")
            assertEquals("pixel", name)
            assertEquals("1000:1000,1000,998", ids)
        }
    }

    @Test fun withoutOneLinuxIsRoots() {
        archImage()
        LinuxAccount(rootfs).run {
            assertNull(name)
            assertEquals("/root", home)
        }
    }

    @Test fun namesComeFromThePhones() {
        assertEquals("xiaomi", LinuxAccount.userName("Xiaomi 17 Ultra"))
        assertEquals("xiaomi-17-ultra", LinuxAccount.hostName("Xiaomi 17 Ultra"))
        assertEquals("plus", LinuxAccount.userName("17 Plus"))
        assertEquals("user", LinuxAccount.userName("17"))
        assertEquals("phone", LinuxAccount.hostName("!"))
    }
}

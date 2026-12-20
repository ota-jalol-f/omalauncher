package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LinkSourceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val system by lazy { folder.newFolder("usr", "share", "applications") }
    private val user by lazy { folder.newFolder("user") }

    private fun entry(
        dir: File,
        id: String,
        vararg fields: String,
    ) = File(dir, "$id.desktop").writeText("[Desktop Entry]\nType=Application\nName=$id\n" + fields.joinToString("\n") + "\n")

    @Test
    fun aProgramsOwnSchemesComeFromItsDesktopEntry() {
        entry(system, "org.example.App", "Exec=app %U", "MimeType=text/html;x-scheme-handler/https;x-scheme-handler/Example;")
        assertEquals(listOf("example"), ownSchemes("org.example.App", folder.root, user))
    }

    @Test
    fun aHiddenEntryOfTheSameProgramCounts() {
        entry(system, "editor", "Exec=/usr/bin/editor %F", "StartupWMClass=Editor")
        entry(system, "editor-links", "Exec=/usr/bin/editor --open-url %U", "NoDisplay=true", "MimeType=x-scheme-handler/editor;")
        entry(system, "other", "Exec=other", "MimeType=x-scheme-handler/other;")
        assertEquals(listOf("editor"), ownSchemes("Editor", folder.root, user))
    }

    @Test
    fun aProgramWithoutItsOwnHasNone() {
        entry(system, "browser", "Exec=browser %U", "MimeType=x-scheme-handler/http;x-scheme-handler/https;")
        assertEquals(emptyList<String>(), ownSchemes("browser", folder.root, user))
        assertEquals(emptyList<String>(), ownSchemes("unheard-of", folder.root, user))
    }

    @Test
    fun theLinkReturnsToTheSchemeItNames() {
        assertEquals("two", returningLink("https://example.com/start?a=1&redirect_uri=two%3A%2F%2Fdone", listOf("one", "two"))?.scheme)
        assertEquals("one", returningLink("https://example.com/start?redirect_uri=http%3A%2F%2Flocalhost", listOf("one", "two"))?.scheme)
        assertEquals("one", returningLink("https://example.com/", listOf("one"))?.scheme)
        assertNull(returningLink("https://example.com/", emptyList()))
    }

    @Test
    fun theOpenerComesWithTheLink() {
        assertEquals(listOf(30, 20, 1) to "https://example.com/a b", openedBy("30,20,1 https://example.com/a b"))
        assertEquals(emptyList<Int>() to "https://example.com", openedBy(" https://example.com"))
    }

    @Test
    fun theLauncherIsLinuxsBrowser() {
        assertTrue("Exec=/usr/local/bin/xdg-open %u" in browserEntry())
        assertTrue("x-scheme-handler/https;" in browserEntry())
        assertTrue("x-scheme-handler/https=omalauncher-browser.desktop\n" in browserDefaults())
    }
}

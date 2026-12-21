package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OpenBridgeTest {
    @Test
    fun absolutePathsAreFiles() {
        assertEquals("/root/notes.txt", xdgOpenPath("/root/notes.txt"))
    }

    @Test
    fun fileUrisAreReadOut() {
        assertEquals("/root/a b.pdf", xdgOpenPath("file:///root/a%20b.pdf"))
        assertEquals("/root/の.pdf", xdgOpenPath("file:///root/%E3%81%AE.pdf"))
        assertEquals("/root/x.html", xdgOpenPath("file:///root/x.html#top"))
        assertEquals("/root/x.html", xdgOpenPath("file:///root/x.html?a=1"))
        assertEquals("/root/x", xdgOpenPath("file:/root/x"))
        assertEquals("/root/100%", xdgOpenPath("file:///root/100%"))
        assertEquals("/root/%zz", xdgOpenPath("file:///root/%zz"))
    }

    @Test
    fun anythingElseIsNoFile() {
        assertNull(xdgOpenPath("https://example.com"))
        assertNull(xdgOpenPath("mailto:a@example.com"))
        assertNull(xdgOpenPath("notes.txt"))
        assertNull(xdgOpenPath("file://host/root/x"))
    }
}

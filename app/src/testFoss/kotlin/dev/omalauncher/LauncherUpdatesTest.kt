package dev.omalauncher

import dev.omalauncher.LauncherUpdates.Companion.compareVersions
import dev.omalauncher.LauncherUpdates.Companion.newerRelease
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherUpdatesTest {
    private fun release(
        tag: String,
        draft: Boolean = false,
        prerelease: Boolean = false,
        apk: Boolean = false,
    ): String {
        val assets =
            if (apk) """[{"name":"a-$tag.apk","browser_download_url":"https://dl/a-$tag.apk"},{"name":"a-$tag.apk.sha256","browser_download_url":"https://dl/a-$tag.apk.sha256"}]""" else "[]"
        return """{"tag_name":"$tag","draft":$draft,"prerelease":$prerelease,"html_url":"https://github.com/x/releases/tag/$tag","assets":$assets}"""
    }

    private fun releases(vararg r: String) = r.joinToString(",", "[", "]")

    @Test fun findsTheNewestNewerRelease() {
        val json = releases(release("v1.4.0"), release("v1.6.0"), release("v1.5.0"))
        val newer = newerRelease(json, "1.4.0")!!
        assertEquals("1.6.0", newer.version)
        assertEquals("https://github.com/x/releases/tag/v1.6.0", newer.page)
        assertNull(newer.apk)
    }

    @Test fun nothingWhenUpToDateOrAhead() {
        val json = releases(release("v1.4.0"), release("v1.3.0"))
        assertNull(newerRelease(json, "1.4.0"))
        assertNull(newerRelease(json, "1.5.0"))
    }

    @Test fun skipsDraftsPrereleasesAndOtherTags() {
        val json = releases(release("v2.0.0", draft = true), release("v1.9.0", prerelease = true), release("mesa-zink-26.2.4"), release("v1.4.0"))
        assertNull(newerRelease(json, "1.4.0"))
    }

    @Test fun comparesVersionPartsAsNumbers() {
        assertTrue(compareVersions("1.10.0", "1.9.2") > 0)
        assertTrue(compareVersions("0.20.0", "1.0.0") < 0)
        assertEquals(0, compareVersions("1.4", "1.4.0"))
    }

    @Test fun forkBuildsCountAfterTheirUpstreamVersion() {
        assertTrue(compareVersions("1.15.0-avalv.2", "1.15.0-avalv.1") > 0)
        assertTrue(compareVersions("1.15.0-avalv.10", "1.15.0-avalv.9") > 0)
        assertTrue(compareVersions("1.16.0-avalv.1", "1.15.0-avalv.9") > 0)
        assertTrue(compareVersions("1.15.0-avalv.1", "1.15.0") > 0)
        assertEquals(0, compareVersions("1.15.0-avalv.3", "1.15.0-avalv.3"))
    }

    @Test fun findsTheForkReleaseAndItsApk() {
        val json = releases(release("1.15.0-avalv.5", apk = true), release("1.15.0-avalv.7", apk = true), release("1.15.0-avalv.6", apk = true))
        val newer = newerRelease(json, "1.15.0-avalv.5")!!
        assertEquals("1.15.0-avalv.7", newer.version)
        assertEquals("https://dl/a-1.15.0-avalv.7.apk", newer.apk)
        assertEquals("https://dl/a-1.15.0-avalv.7.apk.sha256", newer.sums)
        assertNull(newerRelease(json, "1.15.0-avalv.7"))
    }
}

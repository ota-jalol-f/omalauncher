package dev.omalauncher.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.file.Files

class LinuxLocaleTest {
    private val sources =
        Files.createTempDirectory("locales").toFile().apply {
            listOf("ru_RU", "ru_UA", "de_DE", "de_AT", "zh_CN", "zh_TW", "id_ID", "pt_BR", "pt_PT", "sr_RS").forEach { resolve(it).writeText("") }
        }

    @Test fun thePhonesRegionWinsWhenGlibcHasIt() {
        assertEquals("de_AT", localeSource("de", "AT", sources))
        assertEquals("ru_RU", localeSource("ru-RU", "UA", sources))
        assertEquals("pt_PT", localeSource("pt", "PT", sources))
    }

    @Test fun anUnknownRegionFallsBackToTheLanguagesHome() {
        assertEquals("ru_RU", localeSource("ru", "US", sources))
        assertEquals("pt_BR", localeSource("pt", "", sources))
        assertEquals("sr_RS", localeSource("sr", "", sources))
    }

    @Test fun scriptsAndOldCodesMapToGlibcNames() {
        assertEquals("zh_TW", localeSource("zh-Hant", "", sources))
        assertEquals("zh_CN", localeSource("zh-Hans", "TW", sources))
        assertEquals("id_ID", localeSource("in", "", sources))
    }

    @Test fun englishAndUnknownLanguagesStayPlain() {
        assertNull(localeSource("en-GB", "GB", sources))
        assertNull(localeSource("xx", "", sources))
    }
}

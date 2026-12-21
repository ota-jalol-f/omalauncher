package dev.omalauncher.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationTest {
    @Test fun languageTagsBecomeFirefoxCodes() {
        assertEquals("ru", Translation.code("ru-RU"))
        assertEquals("en", Translation.code("en-US"))
        assertEquals("zh-Hant", Translation.code("zh-TW"))
        assertEquals("zh-Hant", Translation.code("zh-HK"))
        assertEquals("zh-Hant", Translation.code("zh-Hant"))
        assertEquals("zh-Hans", Translation.code("zh-CN"))
        assertEquals("zh-Hans", Translation.code("zh"))
    }

    @Test fun everyPackTranslatesBothWaysWithEnglishFromItsOwnFiles() {
        for (pack in Translation.packs) {
            assertEquals(pack.language to Translation.ENGLISH, pack.toEnglish.from to pack.toEnglish.to)
            assertEquals(Translation.ENGLISH to pack.language, pack.fromEnglish.from to pack.fromEnglish.to)
            assertTrue(Translation.known(pack.language))
        }
        assertEquals(Translation.packs.size, Translation.packs.map { it.language }.distinct().size)
    }

    @Test fun chineseGetsChinesePunctuation() {
        assertEquals("呃，不。當手機關閉時會成功嗎？共1,000個", Translation.chinesePunctuation("呃,不。當手機關閉時會成功嗎?共1,000個"))
    }
}

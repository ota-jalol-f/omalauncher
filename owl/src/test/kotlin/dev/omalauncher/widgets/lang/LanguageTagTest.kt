package dev.omalauncher.widgets.lang

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageTagTest {
    @Test fun languageTagsAreLanguageAndRegion() {
        for (tag in listOf("ru", "ru-RU", "en-US", "zh-TW", "zh-Hant-TW", "es-419", "yue")) assertTrue(tag, isLanguageTag(tag))
        for (tag in listOf("", "russian", "ru_RU", "ru-", "zh-TWN", "-RU", "1a")) assertFalse(tag, isLanguageTag(tag))
    }
}

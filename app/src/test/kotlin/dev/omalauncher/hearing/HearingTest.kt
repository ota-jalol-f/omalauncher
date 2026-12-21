package dev.omalauncher.hearing

import dev.omalauncher.widgets.lang.SPEECH_ENGINES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HearingTest {
    @Test fun theWritingTellsAPairApart() {
        val pair = listOf("ru-RU", "zh-TW")
        assertEquals("ru-RU", Scripts.languageOf("Привет, как дела?", pair))
        assertEquals("zh-TW", Scripts.languageOf("你好，今天天氣很好", pair))
        assertEquals("en-US", Scripts.languageOf("Hello there", listOf("zh-TW", "en-US")))
        assertEquals("ja", Scripts.languageOf("こんにちは", listOf("ja", "en")))
    }

    @Test fun oneLanguageIsThatLanguage() = assertEquals("ru-RU", Scripts.languageOf("hello", listOf("ru-RU")))

    @Test fun twoLanguagesInOneWritingStayUnknown() {
        assertNull(Scripts.languageOf("Привіт", listOf("ru-RU", "uk-UA")))
        assertNull(Scripts.languageOf("123", listOf("ru-RU", "zh-TW")))
    }

    @Test fun everyModelIsAnEngineWidgetsCanAskFor() = assertTrue(LocalModel.ALL.all { it.id in SPEECH_ENGINES })

    @Test fun oneModelThatKnowsEveryLanguageListens() {
        val both = listOf(LocalModel.PARAKEET, LocalModel.SENSE_VOICE)
        assertEquals(listOf(LocalModel.PARAKEET), LocalModel.cover(both, listOf("ru", "en"), canTellApart = false))
        assertEquals(listOf(LocalModel.SENSE_VOICE), LocalModel.cover(both, listOf("zh", "en"), canTellApart = false))
    }

    @Test fun twoModelsNeedTheLanguageTold() {
        val both = listOf(LocalModel.PARAKEET, LocalModel.SENSE_VOICE)
        assertNull(LocalModel.cover(both, listOf("ru", "zh"), canTellApart = false))
        assertEquals(both, LocalModel.cover(both, listOf("ru", "zh"), canTellApart = true))
        assertNull(LocalModel.cover(listOf(LocalModel.PARAKEET), listOf("ru", "zh"), canTellApart = true))
    }

    @Test fun eachLanguageGoesToItsBestModelWhenTheyCanBeToldApart() {
        val all = LocalModel.ALL
        assertEquals(listOf(LocalModel.GIGAAM, LocalModel.SENSE_VOICE), LocalModel.cover(all, listOf("ru", "zh"), canTellApart = true))
        assertEquals(listOf(LocalModel.GIGAAM, LocalModel.DOLPHIN), LocalModel.cover(all, listOf("ru", "vi"), canTellApart = true))
        assertEquals(listOf(LocalModel.DOLPHIN), LocalModel.cover(all, listOf("ru", "vi"), canTellApart = false))
    }

    @Test fun russianGoesToGigaAmAndMixedLanguagesToOneModelThatKnowsThemAll() {
        assertEquals(listOf(LocalModel.GIGAAM), LocalModel.cover(LocalModel.ALL, listOf("ru"), canTellApart = false))
        assertEquals(listOf(LocalModel.PARAKEET), LocalModel.cover(LocalModel.ALL, listOf("ru", "en"), canTellApart = false))
        assertEquals(listOf(LocalModel.PARAKEET), LocalModel.cover(listOf(LocalModel.PARAKEET), listOf("ru"), canTellApart = false))
    }

    @Test fun theUniversalModelHearsWhatNoOtherKnows() {
        assertEquals(listOf(LocalModel.OMNILINGUAL), LocalModel.cover(LocalModel.ALL, listOf("sw"), canTellApart = false))
        assertEquals(listOf(LocalModel.GIGAAM, LocalModel.OMNILINGUAL), LocalModel.cover(LocalModel.ALL, listOf("ru", "sw"), canTellApart = true))
        assertNull(LocalModel.cover(listOf(LocalModel.PARAKEET), listOf("sw"), canTellApart = true))
    }

    private fun voice(vararg v: Float) = v

    @Test fun eachNewVoiceGetsTheNextLetter() {
        val book = SpeakerBook()
        assertEquals("A", book.who(voice(1f, 0f, 0f), long = true))
        assertEquals("B", book.who(voice(0f, 1f, 0f), long = true))
        assertEquals("A", book.who(voice(0.9f, 0.1f, 0f), long = true))
        assertEquals("C", book.who(voice(0f, 0f, 1f), long = true))
        assertEquals(3, book.size)
    }

    @Test fun aShortPhraseNeverMakesANewVoice() {
        val book = SpeakerBook()
        assertNull(book.who(voice(1f, 0f, 0f), long = false))
        assertEquals("A", book.who(voice(1f, 0f, 0f), long = true))
        assertNull(book.who(voice(0f, 1f, 0f), long = false))
        assertEquals("A", book.who(voice(0.7f, 0.3f, 0f), long = false))
    }

    @Test fun aDoubtfulMatchDoesNotDriftAVoice() {
        val book = SpeakerBook()
        assertEquals("A", book.who(voice(1f, 0f, 0f), long = true))
        repeat(5) { assertEquals("A", book.who(voice(0.6f, 0.8f, 0f), long = true)) }
        assertEquals("A", book.who(voice(1f, 0f, 0f), long = true))
        assertEquals("B", book.who(voice(0.4f, 0.92f, 0f), long = true))
    }

    @Test fun anUnknownTokenInRussianIsTheLetterParakeetLacks() {
        assertEquals("Ну и чё? Вот я говорю.", Scripts.fillUnknown("Ну и ч<unk>? Вот я говорю."))
        assertEquals("Ёлка уже зелёная", Scripts.fillUnknown("<unk>лка уже зел<unk>ная"))
        assertEquals("Он ещё здесь. Ёж пришёл", Scripts.fillUnknown("Он ещ<unk> здесь. <unk>ж приш<unk>л"))
        assertEquals("hello, world", Scripts.fillUnknown("hello <unk>, world"))
        assertEquals("hello world", Scripts.fillUnknown("hello <unk> world"))
        assertEquals("plain", Scripts.fillUnknown("plain"))
    }

    private val a = floatArrayOf(1f, 0f, 0.1f)

    private val b = floatArrayOf(0f, 1f, 0.1f)

    private fun turns(
        vararg prints: FloatArray?,
        shortest: Int = 12800,
    ) = Turns.split(prints.toList(), hop = 8000, window = 24000, total = 8000 * (prints.size - 1) + 24000, shortest = shortest, apart = 0.45f)

    @Test fun aPhraseSplitsWhereTheVoiceChanges() {
        val t = turns(a, a, a, a, b, b, b, b)
        assertEquals(2, t.size)
        assertEquals(0, t[0].first)
        assertEquals(t[0].last + 1, t[1].first)
        assertEquals(8000 * 4 + 8000, t[1].first)
    }

    @Test fun oneOddPrintDoesNotSplitAPhrase() = assertEquals(1, turns(a, a, a, b, a, a, a).size)

    @Test fun aVoiceTooShortJoinsTheTurnBefore() {
        assertEquals(2, turns(a, a, a, a, a, a, b, b).size)
        assertEquals(1, turns(a, a, a, a, a, a, b, b, shortest = 40000).size)
    }

    @Test fun threeVoicesMakeThreeTurns() = assertEquals(3, turns(a, a, a, a, b, b, b, b, floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, 0f, 1f), floatArrayOf(0f, 0f, 1f)).size)
}

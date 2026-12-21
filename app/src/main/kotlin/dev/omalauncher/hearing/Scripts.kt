package dev.omalauncher.hearing

import java.lang.Character.UnicodeScript
import java.util.Locale

object Scripts {
    fun languageOf(
        text: String,
        asked: List<String>,
    ): String? {
        if (asked.size == 1) return asked[0]
        val counts = HashMap<UnicodeScript, Int>()
        text.codePoints().filter(Character::isLetter).forEach { counts.merge(family(UnicodeScript.of(it)), 1, Int::plus) }
        val main = counts.maxByOrNull { it.value }?.key ?: return null
        return asked.filter { scriptOf(it) == main }.singleOrNull()
    }

    fun scriptOf(tag: String): UnicodeScript? {
        val locale = Locale.forLanguageTag(tag)
        val name = locale.getDisplayLanguage(locale)
        return name.codePoints().filter(Character::isLetter).toArray().firstOrNull()?.let { family(UnicodeScript.of(it)) }
    }

    private val UNKNOWN = Regex("(\\s*)<unk>(\\s*)")

    fun fillUnknown(text: String): String {
        if ("<unk>" !in text) return text
        return UNKNOWN.replace(text) { m ->
            val lead = m.groupValues[1]
            val tail = m.groupValues[2]
            val before = text.getOrNull(m.range.first - 1)
            val after = text.getOrNull(m.range.last + 1)
            val russian = listOf(before, after).any { it != null && UnicodeScript.of(it.code) == UnicodeScript.CYRILLIC }
            when {
                russian -> {
                    val sentenceStart = text.substring(0, m.range.first).trimEnd().let { it.isEmpty() || it.last() in ".!?…" }
                    lead + (if (sentenceStart && (before == null || !before.isLetter() || lead.isNotEmpty())) "Ё" else "ё") + tail
                }
                before == null || after == null || !after.isLetterOrDigit() -> ""
                else -> if (lead.isEmpty() && tail.isEmpty()) "" else " "
            }
        }.trim()
    }

    private fun family(script: UnicodeScript) =
        when (script) {
            UnicodeScript.HIRAGANA, UnicodeScript.KATAKANA -> UnicodeScript.HAN
            else -> script
        }
}

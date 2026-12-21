package dev.omalauncher.ui.desk

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import android.view.ContextThemeWrapper
import java.util.Locale

val DESK_LANGUAGES = listOf("en", "ar", "cs", "de", "es", "fa", "fr", "hu", "id", "it", "ja", "ko", "pl", "pt", "ru", "th", "tr", "uk", "vi", "zh-Hans", "zh-Hant")

class DeskStrings(
    private val base: Context,
    private val prefs: DeskPrefs,
) {
    @Volatile private var made: Pair<String, Context>? = null

    val context: Context
        get() = prefs.language.let { tag -> made?.takeIf { it.first == tag }?.second ?: deskContext(base, tag).also { made = tag to it } }

    fun get(id: Int): String = context.getString(id)
}

fun deskContext(
    base: Context,
    tag: String,
): Context {
    if (tag.isEmpty()) return base
    val language = Configuration().apply { setLocales(LocaleList.forLanguageTags(tag)) }
    return ContextThemeWrapper(base, base.theme).apply { applyOverrideConfiguration(language) }
}

fun languageName(tag: String): String {
    val locale = Locale.forLanguageTag(tag)
    return locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
}

package dev.omalauncher.linux

import androidx.annotation.WorkerThread
import java.io.File
import java.util.Locale

class LinuxLocale(
    private val proot: Proot,
) {
    private val conf get() = File(proot.rootfs, "etc/locale.conf")

    val current: String
        get() =
            runCatching { conf.readLines() }
                .getOrDefault(emptyList())
                .firstNotNullOfOrNull { it.trim().removePrefix("LANG=").takeIf { v -> v != it.trim() && v.isNotEmpty() } }
                ?: PLAIN

    @WorkerThread
    fun follow(
        tag: String,
        country: String,
    ) = synchronized(this) {
        val wanted = localeSource(tag, country, File(proot.rootfs, "usr/share/i18n/locales"))?.let { "$it.UTF-8" } ?: PLAIN
        if (wanted == current) return@synchronized
        if (wanted != PLAIN) {
            val source = wanted.removeSuffix(".UTF-8")
            if (proot.run("localedef -i $source -f UTF-8 $wanted", root = true) != 0) return@synchronized
        }
        conf.writeText("LANG=$wanted\n")
    }

    companion object {
        const val PLAIN = "C.UTF-8"
        val REGIONS =
            mapOf(
                "ar" to "EG", "cs" to "CZ", "de" to "DE", "es" to "ES", "fa" to "IR", "fr" to "FR", "hu" to "HU", "id" to "ID",
                "it" to "IT", "ja" to "JP", "ko" to "KR", "pl" to "PL", "pt" to "BR", "ru" to "RU", "th" to "TH", "tr" to "TR",
                "uk" to "UA", "vi" to "VN", "zh" to "CN",
            )
    }
}

internal fun localeSource(
    tag: String,
    country: String,
    sources: File,
): String? {
    val locale = Locale.forLanguageTag(tag)
    val language = if (locale.language == "in") "id" else locale.language
    if (language.isEmpty() || language == "en") return null
    val region =
        when (locale.script) {
            "Hant" -> "TW"
            "Hans" -> "CN"
            else -> locale.country.ifEmpty { country }
        }
    return listOfNotNull("${language}_$region", LinuxLocale.REGIONS[language]?.let { "${language}_$it" })
        .firstOrNull { File(sources, it).isFile }
        ?: sources.list()?.filter { it.startsWith("${language}_") && it.length == language.length + 3 }?.minOrNull()
}

package dev.omalauncher.linux

import androidx.annotation.WorkerThread
import java.io.File
import java.util.Locale

class LinuxLocale(
    private val proot: Proot,
) {
    private val conf get() = File(proot.rootfs, "etc/locale.conf")
    private val gen get() = File(proot.rootfs, "etc/locale.gen")

    @Volatile private var known: String? = null

    val current: String
        get() = known ?: read().also { known = it }

    private fun read() =
        runCatching { conf.readLines() }
            .getOrDefault(emptyList())
            .firstNotNullOfOrNull { line -> line.trim().takeIf { it.startsWith("LANG=") }?.removePrefix("LANG=")?.trim('"', '\'')?.takeIf { it.isNotEmpty() } }
            ?: PLAIN

    @WorkerThread
    fun follow(
        tag: String,
        country: String,
    ) = synchronized(this) {
        val wanted = localeSource(tag, country, File(proot.rootfs, "usr/share/i18n/locales"))?.let { "$it.UTF-8" } ?: PLAIN
        known = null
        if (wanted == current && (wanted == PLAIN || listed(wanted))) return@synchronized
        if (wanted != PLAIN && !build(wanted)) return@synchronized
        val others = runCatching { conf.readLines() }.getOrDefault(emptyList()).filter { it.isNotBlank() && !it.trim().startsWith("LANG=") }
        conf.writeText((listOf("LANG=$wanted") + others).joinToString("\n", postfix = "\n"))
        known = wanted
    }

    private fun listed(name: String) = runCatching { gen.readLines() }.getOrDefault(emptyList()).any { it.trim().startsWith("$name ") }

    private fun build(name: String): Boolean {
        if (!gen.isFile) return proot.run("localedef -i '${name.removeSuffix(".UTF-8")}' -f UTF-8 '$name'", root = true) == 0
        val lines = gen.readLines()
        val entry = "$name UTF-8"
        val enabled = lines.map { if (it.trim().removePrefix("#").trim() == entry) entry else it }
        gen.writeText((if (entry in enabled) enabled else enabled + entry).joinToString("\n", postfix = "\n"))
        return proot.run("locale-gen", root = true) == 0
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

private val GLIBC_NAME = Regex("[a-z]{2,3}_[A-Z]{2}")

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
    return listOfNotNull("${language}_$region", LinuxLocale.REGIONS[language]?.let { "${language}_$it" }).filter { GLIBC_NAME.matches(it) }
        .firstOrNull { File(sources, it).isFile }
        ?: sources.list()?.filter { it.startsWith("${language}_") && GLIBC_NAME.matches(it) }?.minOrNull()
}

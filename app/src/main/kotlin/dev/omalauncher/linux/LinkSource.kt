package dev.omalauncher.linux

import java.io.File
import java.net.URLDecoder

class ReturningLink(
    val url: String,
    val scheme: String,
)

fun returningLink(
    url: String,
    schemes: List<String>,
): ReturningLink? {
    val query = url.substringBefore('#').substringAfter('?', "")
    val returnsTo = query.split('&').firstOrNull { it.substringBefore('=') == "redirect_uri" }?.substringAfter('=', "").orEmpty()
    val named = runCatching { URLDecoder.decode(returnsTo, "UTF-8") }.getOrDefault("").substringBefore(':').lowercase()
    return ReturningLink(url, schemes.firstOrNull { it == named } ?: schemes.firstOrNull() ?: return null)
}

fun ownSchemes(
    appId: String,
    rootfs: File,
    applications: File,
): List<String> {
    val entries = desktopFiles(rootfs, applications).mapNotNull { file -> runCatching { desktopFields(file) }.getOrNull()?.let { file.nameWithoutExtension to it } }
    val own = entries.filter { (id, fields) -> matchesAppId(id, fields["StartupWMClass"], appId) }
    val programs = own.mapNotNull { (_, fields) -> program(fields["Exec"]) }.toSet()
    return entries
        .filter { entry -> entry in own || program(entry.second["Exec"]) in programs }
        .filter { (_, fields) -> fields["Hidden"] != "true" }
        .flatMap { (_, fields) -> fields["MimeType"].orEmpty().split(';') }
        .filter { it.trim().startsWith(SCHEME_TYPE) }
        .map { it.trim().removePrefix(SCHEME_TYPE).lowercase() }
        .filter { it !in SHARED_SCHEMES }
        .distinct()
}

private fun program(exec: String?): String? = exec?.trim()?.let { if (it.startsWith('"')) it.drop(1).substringBefore('"') else it.substringBefore(' ') }?.substringAfterLast('/')?.ifEmpty { null }

private const val SCHEME_TYPE = "x-scheme-handler/"

private val SHARED_SCHEMES = setOf("http", "https", "mailto", "file", "ftp", "tel", "sms", "about", "unknown")

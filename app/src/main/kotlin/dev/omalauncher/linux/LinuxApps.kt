package dev.omalauncher.linux

import java.io.File

data class LinuxApp(
    val name: String,
    val exec: String,
    val terminal: Boolean,
    /** Desktop file id (foot.desktop -> "foot"); GUI apps usually use it as their Wayland app_id. */
    val id: String,
    val wmClass: String?,
    val icon: String? = null,
)

fun LinuxApp.matches(appId: String): Boolean = matchesAppId(id, wmClass, appId)

internal fun matchesAppId(
    entry: String,
    wmClass: String?,
    appId: String,
): Boolean = entry.equals(appId, true) || wmClass.equals(appId, true) || entry.substringAfterLast('.').equals(appId, true)

private val FIELD_CODE = Regex("%[fFuUdDnNickvm]")

/** A user entry replaces the system one with the same file name (XDG), so a NoDisplay=true file in ~/.local/share/applications hides a package's entry. */
fun loadLinuxApps(
    rootfs: File,
    applications: File,
): List<LinuxApp> {
    val files = desktopFiles(rootfs, applications)
    val entries =
        // An entry may be a link to an absolute guest path (AUR packages link from /opt), which the host can't open.
        files.mapNotNull { runCatching { parseDesktopEntry(it) }.getOrNull() }
    return withCliApps(entries, files.mapTo(HashSet()) { it.nameWithoutExtension }, rootfs)
        .distinctBy { it.name }
        .sortedBy { it.name.lowercase() }
}

internal fun desktopFiles(
    rootfs: File,
    applications: File,
): List<File> =
    listOf(applications, File(rootfs, "usr/share/applications"))
        .flatMap { it.listFiles { f -> f.extension == "desktop" }.orEmpty().toList() }
        .distinctBy { it.name }

internal fun desktopFields(file: File): Map<String, String> {
    var inEntry = false
    val fields = mutableMapOf<String, String>()
    file.forEachLine { raw ->
        val line = raw.trim()
        if (line.startsWith("[")) {
            inEntry = line == "[Desktop Entry]"
        } else if (inEntry && '=' in line) {
            val key = line.substringBefore('=')
            fields.putIfAbsent(key, line.substringAfter('='))
        }
    }
    return fields
}

private fun parseDesktopEntry(file: File): LinuxApp? {
    val fields = desktopFields(file)
    if (fields["Type"] != "Application") return null
    if (fields["NoDisplay"] == "true" || fields["Hidden"] == "true") return null
    val name = fields["Name"] ?: return null
    val exec = fields["Exec"]?.replace(FIELD_CODE, "")?.trim() ?: return null
    return LinuxApp(name, exec, fields["Terminal"] == "true", file.nameWithoutExtension, fields["StartupWMClass"], fields["Icon"])
}

private val ICON_SIZES = listOf("256x256", "192x192", "128x128", "96x96", "72x72", "64x64", "48x48")

fun resolveLinuxIcon(
    rootfs: File,
    icon: String,
): File? {
    if (icon.startsWith("/")) return File(rootfs, icon.removePrefix("/")).takeIf { it.isFile && it.extension in ICON_TYPES }
    val candidates =
        ICON_SIZES.map { "usr/share/icons/hicolor/$it/apps/$icon.png" } +
            "usr/share/pixmaps/$icon.png" +
            "root/.local/share/icons/hicolor/256x256/apps/$icon.png" +
            "usr/share/icons/hicolor/scalable/apps/$icon.svg" +
            "usr/share/pixmaps/$icon.svg" +
            "root/.local/share/icons/hicolor/scalable/apps/$icon.svg"
    return candidates.map { File(rootfs, it) }.firstOrNull { it.isFile }
}

private val ICON_TYPES = setOf("png", "svg")

package dev.omalauncher.linux

import androidx.annotation.WorkerThread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class LinuxDefaults(
    private val proot: Proot,
    private val launch: (String) -> Unit,
) {
    class App(
        val entry: String,
        val name: String,
        val guestPath: String,
        val types: Set<String>,
    )

    private val shell by lazy { GuestShell(proot) }

    private fun host(guest: String) = proot.hostFile(guest)

    private val home get() = proot.account.home

    private val dataDirs get() = listOf("$home/.local/share", "/usr/local/share", "/usr/share")

    private val configDirs get() = listOf("$home/.config", "/etc/xdg")

    private var scanned: Pair<Long, List<App>>? = null

    @WorkerThread
    @Synchronized
    private fun apps(): List<App> {
        val dirs = dataDirs.map { "$it/applications" }
        val stamp = dirs.sumOf { host(it).lastModified() }
        scanned?.takeIf { it.first == stamp }?.let { return it.second }
        val seen = HashSet<String>()
        val found = ArrayList<App>()
        for (dir in dirs) {
            val files = host(dir).listFiles { f -> f.name.endsWith(".desktop") }.orEmpty().sortedBy { it.name }
            for (file in files) {
                if (!seen.add(file.name)) continue
                entry(file)?.let { fields ->
                    if (fields["NoDisplay"] == "true" || fields["Hidden"] == "true" || fields["Terminal"] == "true" || fields["Exec"].isNullOrBlank()) return@let
                    val types = fields["MimeType"].orEmpty().split(';').filter { it.isNotBlank() }.toSet()
                    found += App(file.name, fields["Name"] ?: file.name.removeSuffix(".desktop"), "$dir/${file.name}", types)
                }
            }
        }
        scanned = stamp to found
        return found
    }

    private fun entry(file: File): Map<String, String>? {
        val fields = HashMap<String, String>()
        var inside = false
        runCatching {
            file.forEachLine { line ->
                when {
                    line.startsWith("[") -> inside = line.trim() == "[Desktop Entry]"
                    inside && '=' in line -> line.substringBefore('=').trim().takeIf { '[' !in it }?.let { fields.putIfAbsent(it, line.substringAfter('=').trim()) }
                }
            }
        }.onFailure { return null }
        return fields
    }

    private var globs: Pair<Long, List<Triple<Int, String, String>>>? = null

    @WorkerThread
    @Synchronized
    private fun globs(): List<Triple<Int, String, String>> {
        val file = host("/usr/share/mime/globs2")
        globs?.takeIf { it.first == file.lastModified() }?.let { return it.second }
        val list =
            runCatching { file.readLines() }.getOrDefault(emptyList()).mapNotNull { line ->
                if (line.startsWith("#")) return@mapNotNull null
                val parts = line.split(':')
                if (parts.size < 3) return@mapNotNull null
                Triple(parts[0].toIntOrNull() ?: 50, parts[1], parts[2])
            }
        globs = file.lastModified() to list
        return list
    }

    suspend fun type(guestPath: String): String =
        withContext(Dispatchers.IO) {
            if (host(guestPath).isDirectory) return@withContext "inode/directory"
            val name = guestPath.substringAfterLast('/')
            val lower = name.lowercase()
            globs().filter { (_, _, glob) -> matches(glob, name) || matches(glob, lower) }
                .maxWithOrNull(compareBy<Triple<Int, String, String>> { it.first }.thenBy { it.third.length })?.second ?: "application/octet-stream"
        }

    private fun matches(
        glob: String,
        name: String,
    ): Boolean =
        when {
            glob.startsWith("*") && glob.indexOfAny(charArrayOf('*', '?', '['), 1) < 0 -> name.endsWith(glob.substring(1))
            glob.indexOfAny(charArrayOf('*', '?', '[')) < 0 -> name == glob
            else -> Regex(glob.replace(".", "\\.").replace("*", ".*").replace("?", ".")).matches(name)
        }

    private fun listed(
        file: File,
        section: String,
        type: String,
    ): List<String>? {
        var inside = false
        var value: String? = null
        runCatching {
            file.forEachLine { line ->
                if (line.startsWith("[")) {
                    inside = line.trim() == section
                } else if (inside && value == null && line.substringBefore('=').trim() == type) {
                    value = line.substringAfter('=')
                }
            }
        }
        return value?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() }
    }

    suspend fun default(type: String): String? =
        withContext(Dispatchers.IO) {
            val lists = configDirs.map { "$it/mimeapps.list" } + dataDirs.map { "$it/applications/mimeapps.list" }
            for (list in lists) listed(host(list), "[Default Applications]", type)?.firstOrNull()?.let { return@withContext it }
            for (dir in dataDirs) listed(host("$dir/applications/mimeinfo.cache"), "[MIME Cache]", type)?.firstOrNull()?.let { return@withContext it }
            null
        }

    suspend fun handler(type: String): App? {
        val entry = default(type)?.takeIf { it != ANDROID } ?: return null
        return withContext(Dispatchers.IO) { apps().firstOrNull { it.entry == entry } }
    }

    suspend fun openers(type: String): List<App> = withContext(Dispatchers.IO) { apps().filter { type in it.types } }

    suspend fun browsers(): List<App> = openers("x-scheme-handler/https")

    suspend fun browser(): String = default("x-scheme-handler/https") ?: ANDROID

    suspend fun chooseBrowser(entry: String) = output("xdg-settings set default-web-browser ${shellQuote(entry)}")

    suspend fun choose(
        type: String,
        entry: String,
    ) = output("xdg-mime default ${shellQuote(entry)} ${shellQuote(type)}")

    fun open(
        app: App,
        guestPath: String,
    ) = launch("gio launch ${shellQuote(app.guestPath)} ${shellQuote(guestPath)}")

    private suspend fun output(script: String) = runCatching { shell.run(script, timeoutSeconds = 20).out }.getOrDefault("")

    companion object {
        const val ANDROID = "omalauncher-browser.desktop"
    }
}

package dev.omalauncher.linux

import androidx.annotation.WorkerThread
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

class LinuxAccount(
    private val rootfs: File,
) {
    private class Read(
        val stamp: Long,
        val entry: Entry?,
    )

    @Volatile private var last: Read? = null

    private val entry: Entry?
        get() {
            val stamp = File(rootfs, "etc/passwd").lastModified() xor File(rootfs, GRANT).lastModified()
            last?.takeIf { it.stamp == stamp }?.let { return it.entry }
            return read().also { last = Read(stamp, it) }
        }

    val name get() = entry?.name

    val home get() = entry?.home ?: ROOT_HOME

    val ids get() = entry?.let { "$ID:$ID," + (listOf(ID) + memberships(it.name)).distinct().joinToString(",") }

    private class Entry(
        val name: String,
        val home: String,
    )

    private fun read(): Entry? {
        if (!File(rootfs, GRANT).isFile) return null
        val fields = etc("passwd").map { it.split(':') }.firstOrNull { it.size >= 7 && it[2] == "$ID" } ?: return null
        return Entry(fields[0], fields[5])
    }

    private fun etc(name: String) = File(rootfs, "etc/$name").run { if (isFile) readLines() else emptyList() }

    private fun memberships(name: String) =
        etc("group").map { it.split(':') }.filter { it.size >= 4 && name in it[3].split(',') }.mapNotNull { it[2].toIntOrNull() }

    @WorkerThread
    fun create(wanted: String) {
        val taken = etc("passwd").map { it.split(':') }.filter { it.size >= 7 }
        val before = taken.firstOrNull { it[2] == "$ID" }
        val others = taken.filter { it !== before }.map { it[0] }.toSet() + etc("group").map { it.substringBefore(':') }.filter { it != before?.get(0) }
        val name = generateSequence(1) { it + 1 }.map { if (it == 1) wanted else "$wanted$it" }.first { it !in others }
        val home = "/home/$name"
        edit("passwd", before?.get(0), name, "$name:x:$ID:$ID::$home:/bin/bash") { it.toMutableList().apply { this[5] = home }.joinToString(":") }
        edit("shadow", before?.get(0), name, "$name:!:19000:0:99999:7:::") { it.joinToString(":") }
        edit("group", before?.get(0), name, "$name:x:$ID:") { it.joinToString(":") }
        edit("gshadow", before?.get(0), name, "$name:!::") { it.joinToString(":") }
        join(name, "wheel")
        withWritable(rootfs) { moveHome(before?.get(5), home) }
        grant(name)
        last = null
    }

    private fun edit(
        file: String,
        before: String?,
        name: String,
        fresh: String,
        change: (List<String>) -> String,
    ) {
        val lines = etc(file)
        if (lines.isEmpty() && file.endsWith("shadow")) return
        val at = if (before == null) -1 else lines.indexOfFirst { it.substringBefore(':') == before }
        val renamed =
            lines.mapIndexed { i, line ->
                val fields = line.split(':').toMutableList()
                if (i == at) fields[0] = name
                if ("group" in file || file == "gshadow") fields[fields.lastIndex] = fields.last().split(',').joinToString(",") { if (it == before && before != null) name else it }
                if (i == at) change(fields) else fields.joinToString(":")
            }
        write(file, if (at >= 0) renamed else renamed + fresh)
    }

    private fun join(
        name: String,
        group: String,
    ) {
        for (file in listOf("group", "gshadow")) {
            val lines = etc(file)
            if (lines.isEmpty()) continue
            write(
                file,
                lines.map { line ->
                    val fields = line.split(':').toMutableList()
                    val members = fields.last().split(',').filter { it.isNotEmpty() }
                    if (fields[0] != group || name in members) line else (fields.dropLast(1) + (members + name).joinToString(",")).joinToString(":")
                },
            )
        }
    }

    private fun write(
        file: String,
        lines: List<String>,
    ) = File(rootfs, "etc/$file").writeText(lines.joinToString("\n", postfix = "\n"))

    private fun withWritable(
        dir: File,
        work: () -> Unit,
    ) {
        val closed = !dir.canWrite()
        if (closed) dir.setWritable(true, true)
        try {
            work()
        } finally {
            if (closed) dir.setWritable(false, true)
        }
    }

    private fun at(guest: String) = File(rootfs, guest.removePrefix("/"))

    private fun moveHome(
        before: String?,
        home: String,
    ) {
        val root = at(ROOT_HOME)
        val target = at(home)
        val current = if (Files.isSymbolicLink(root.toPath())) before?.let(::at) else root
        target.parentFile?.mkdirs()
        if (target.isDirectory && target.list().isNullOrEmpty()) target.delete()
        if (current != null && current != target) check(!target.exists() && current.renameTo(target)) { "couldn't move $current to $target" }
        if (before != null && before != home) at(before).let { if (it.isDirectory && it.list().isNullOrEmpty()) it.delete() }
        Files.deleteIfExists(root.toPath())
        Files.createSymbolicLink(root.toPath(), Paths.get(home.removePrefix("/")))
        if (before != null && before != home && !Files.exists(at(before).toPath())) Files.createSymbolicLink(at(before).toPath(), Paths.get(home.removePrefix("/home/")))
        keepClaudeHistory(target, home)
    }

    private fun keepClaudeHistory(
        dir: File,
        home: String,
    ) {
        val projects = File(dir, ".claude/projects")
        val old = ROOT_HOME.replace('/', '-')
        val new = home.replace(Regex("[/.]"), "-")
        for (name in projects.list().orEmpty()) {
            if (name != old && !name.startsWith("$old-")) continue
            val link = File(projects, new + name.removePrefix(old)).toPath()
            if (!Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS)) Files.createSymbolicLink(link, Paths.get(name))
        }
    }

    private fun grant(name: String) {
        val file = File(rootfs, GRANT)
        file.parentFile?.mkdirs()
        file.delete()
        file.writeText("$name ALL=(ALL:ALL) NOPASSWD: ALL\n")
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.setWritable(false)
    }

    companion object {
        const val ID = 1000
        const val ROOT_HOME = "/root"
        private const val GRANT = "etc/sudoers.d/10-omalauncher"
        private const val LONGEST = 24

        fun words(asciiName: String) = asciiName.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

        const val CHOSEN_NAME = "linux_user_name"

        fun userName(asciiName: String) = words(asciiName).map { it.trimStart { c -> c.isDigit() } }.firstOrNull { it.isNotEmpty() }?.take(LONGEST) ?: "user"

        fun hostName(asciiName: String) = words(asciiName).joinToString("-").take(LONGEST * 2).trim('-').ifEmpty { "phone" }

        fun valid(name: String) = Regex("[a-z_][a-z0-9_-]{0,30}").matches(name)
    }
}

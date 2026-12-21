package dev.omalauncher.linux

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths

internal class DeviceList(
    private val dir: File,
) {
    fun write(vararg more: String) {
        for (name in DIRECTORIES) File(dir, name).mkdirs()
        for (name in FILES + more) File(dir, name).run { if (!exists()) createNewFile() }
        for ((name, target) in LINKS) {
            val at = File(dir, name).toPath()
            if (!Files.exists(at, LinkOption.NOFOLLOW_LINKS)) Files.createSymbolicLink(at, Paths.get(target))
        }
    }

    private companion object {
        val DIRECTORIES = listOf("pts", "shm", "dri", "dma_heap", "snd")
        val FILES = listOf("null", "zero", "random", "urandom", "tty", "ptmx", "kgsl-3d0")
        val LINKS = mapOf("fd" to "/proc/self/fd", "stdin" to "/proc/self/fd/0", "stdout" to "/proc/self/fd/1", "stderr" to "/proc/self/fd/2")
    }
}

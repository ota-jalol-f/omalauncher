package dev.omalauncher.linux

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

internal class LinkChains(
    private val rootfs: Path,
    private val store: Path,
    private val kept: List<Path>,
) {
    class Result(
        val folded: Int,
        val moved: Int,
        val failed: Int,
    ) {
        override fun toString() = "$folded made plain files again, $moved moved to the store, $failed left as they were"
    }

    fun gather(): Result {
        val names = HashMap<Path, MutableList<Path>>()
        Files.walkFileTree(
            rootfs,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(
                    file: Path,
                    attrs: BasicFileAttributes,
                ): FileVisitResult {
                    if (attrs.isSymbolicLink) {
                        val target = runCatching { Files.readSymbolicLink(file) }.getOrNull()
                        if (target != null && target.isAbsolute && chained(target) && !backing(target)) names.getOrPut(target) { ArrayList() }.add(file)
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(
                    file: Path,
                    e: IOException,
                ) = FileVisitResult.CONTINUE
            },
        )
        var folded = 0
        var moved = 0
        var failed = 0
        for ((middle, links) in names) {
            if (kept.any { middle.startsWith(it) }) continue
            val done =
                runCatching {
                    val file = Files.readSymbolicLink(middle)
                    if (!backing(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw IOException("a broken chain")
                    if (links.size == 1) fold(middle, file, links.single()) else move(middle, file, links)
                }
            if (done.isFailure) failed++ else if (links.size == 1) folded++ else moved++
        }
        return Result(folded, moved, failed)
    }

    private fun fold(
        middle: Path,
        file: Path,
        link: Path,
    ) {
        Files.move(file, link, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        Files.delete(middle)
    }

    private fun move(
        middle: Path,
        file: Path,
        links: List<Path>,
    ) {
        val (newMiddle, newFile) = slot(links.size)
        Files.move(file, newFile, StandardCopyOption.ATOMIC_MOVE)
        point(middle, newFile)
        links.forEach { point(it, newMiddle) }
        Files.delete(middle)
    }

    private var next = 0

    private fun slot(links: Int): Pair<Path, Path> {
        while (true) {
            val middle = store.resolve("${PREFIX}chain${System.currentTimeMillis()}x${next++}0001")
            val file = store.resolve("${middle.fileName}.%04d".format(java.util.Locale.ROOT, links))
            if (Files.exists(middle, LinkOption.NOFOLLOW_LINKS) || Files.exists(file, LinkOption.NOFOLLOW_LINKS)) continue
            Files.createSymbolicLink(middle, file)
            return middle to file
        }
    }

    private fun point(
        link: Path,
        target: Path,
    ) {
        val fresh = link.resolveSibling("${link.fileName}.omalauncher-new")
        Files.deleteIfExists(fresh)
        Files.createSymbolicLink(fresh, target)
        Files.move(fresh, link, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    private fun chained(path: Path) = path.fileName?.toString()?.startsWith(PREFIX) == true

    private fun backing(path: Path) = chained(path) && BACKING.containsMatchIn(path.fileName.toString())

    companion object {
        private const val PREFIX = ".l2s."
        private val BACKING = Regex("""\.\d{4}$""")

        fun of(
            rootfs: File,
            prootStore: File,
            burrowStore: File,
        ): LinkChains {
            val root = rootfs.canonicalFile
            return LinkChains(root.toPath(), prootStore.canonicalFile.toPath(), listOf(prootStore, burrowStore).map { it.canonicalFile.toPath() })
        }
    }
}

package dev.omalauncher.linux

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths

class RenderNode(
    private val tree: File,
    private val kgslMesa: File,
    private val gpu: File = File("/dev/kgsl-3d0"),
) {
    val usable get() = gpu.exists() && kgslMesa.exists()

    fun binds(at: (File) -> String): List<String> {
        if (!usable) return emptyList()
        prepare()
        return listOf("-b", "${at(File(tree, "dev/dri"))}:/dev/dri", "-b", "${gpu.path}:/dev/dri/$NAME") +
            GUEST_ROOTS.flatMap { listOf("-B", "${at(File(tree, it.removePrefix("/")))}:$it") }
    }

    @Synchronized
    private fun prepare() {
        val done = File(tree, VERSION)
        val cameras = LinuxCamera.lenses.map { it.device to it.name }
        val marker = cameras.joinToString("\n") { (device, name) -> "$device $name" }
        if (done.isFile && done.readText() == marker) return
        tree.deleteRecursively()
        write("dev/dri/$NAME", "")
        write("$PCI_DEVICE/vendor", "0x$VENDOR\n")
        write("$PCI_DEVICE/device", "0x$DEVICE\n")
        write("$PCI_DEVICE/subsystem_vendor", "0x$VENDOR\n")
        write("$PCI_DEVICE/subsystem_device", "0x$DEVICE\n")
        write("$PCI_DEVICE/class", "0x030000\n")
        write("$PCI_DEVICE/revision", "0x00\n")
        write("$PCI_DEVICE/uevent", "PCI_CLASS=30000\nPCI_ID=$VENDOR:$DEVICE\nPCI_SUBSYS_ID=$VENDOR:$DEVICE\nPCI_SLOT_NAME=$SLOT\n")
        write("$NODE/dev", "$NUMBER\n")
        write("$NODE/uevent", "MAJOR=${NUMBER.substringBefore(':')}\nMINOR=${NUMBER.substringAfter(':')}\nDEVNAME=dri/$NAME\n")
        link("$PCI_DEVICE/subsystem", "/sys/bus/pci")
        link("$NODE/device", "/$PCI_DEVICE")
        link("$NODE/subsystem", "/sys/class/drm")
        link("sys/class/drm/$NAME", "/$NODE")
        link("sys/dev/char/$NUMBER", "/$NODE")
        write("$VIDEO/dev", "$VIDEO_NUMBER\n")
        write("$VIDEO/name", "Phone video decoder\n")
        write("$VIDEO/index", "0\n")
        write("$VIDEO/uevent", "MAJOR=${VIDEO_NUMBER.substringBefore(':')}\nMINOR=${VIDEO_NUMBER.substringAfter(':')}\nDEVNAME=${VideoDecoder.DEVICE}\n")
        link("$VIDEO/subsystem", "/sys/class/video4linux")
        link("sys/dev/char/$VIDEO_NUMBER", "/$VIDEO")
        for ((index, camera) in cameras.withIndex()) {
            val (device, name) = camera
            val node = "sys/class/video4linux/$device"
            write("$node/dev", "81:$index\n")
            write("$node/name", "$name\n")
            write("$node/index", "0\n")
            write("$node/uevent", "MAJOR=81\nMINOR=$index\nDEVNAME=$device\n")
            link("$node/subsystem", "/sys/class/video4linux")
            link("sys/dev/char/81:$index", "/$node")
        }
        done.writeText(marker)
    }

    private fun write(
        path: String,
        text: String,
    ) = File(tree, path).run {
        parentFile?.mkdirs()
        writeText(text)
    }

    private fun link(
        path: String,
        guestTarget: String,
    ) {
        val at = File(tree, path).toPath()
        Files.createDirectories(at.parent)
        if (!Files.exists(at, LinkOption.NOFOLLOW_LINKS)) Files.createSymbolicLink(at, Paths.get(guestTarget))
    }

    companion object {
        private const val VERSION = "v3"
        private const val NAME = "renderD128"
        private const val NUMBER = "226:128"
        private const val SLOT = "0000:00:00.0"
        private const val VENDOR = "5143"
        private const val DEVICE = "0001"
        private const val PCI_DEVICE = "sys/bus/pci/devices/$SLOT"
        private const val NODE = "$PCI_DEVICE/drm/$NAME"
        private const val VIDEO = "sys/class/video4linux/${VideoDecoder.DEVICE}"
        private const val VIDEO_NUMBER = "81:10"
        private val GUEST_ROOTS = listOf("/sys/bus/pci", "/sys/dev/char", "/sys/class/drm", "/sys/class/video4linux")
    }
}

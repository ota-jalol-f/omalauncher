package dev.omalauncher.desk.shell

internal object EventNode {
    @JvmStatic external fun open(path: String): Int

    @JvmStatic external fun describe(fd: Int): String?

    @JvmStatic external fun pointer(fd: Int): Boolean

    @JvmStatic external fun grab(
        fd: Int,
        on: Boolean,
    ): Int

    @JvmStatic external fun read(
        fd: Int,
        into: IntArray,
    ): Int

    @JvmStatic external fun events(
        fd: Int,
        into: IntArray,
    ): Int

    @JvmStatic external fun create(
        name: String,
        vendor: Int,
        product: Int,
    ): Int

    @JvmStatic external fun write(
        fd: Int,
        code: Int,
        down: Boolean,
    ): Int

    @JvmStatic external fun close(fd: Int)
}

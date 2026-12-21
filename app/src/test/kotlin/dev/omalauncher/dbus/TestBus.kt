package dev.omalauncher.dbus

import org.junit.Assume.assumeTrue
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.file.Files

class TestBus : Closeable {
    private val dir = Files.createTempDirectory("bus").toFile()
    private val socket = File(dir, "bus")
    val address = "unix:path=${socket.path}"
    private val daemon: Process

    init {
        val tool = listOf("/usr/bin/dbus-daemon", "/bin/dbus-daemon").firstOrNull { File(it).canExecute() }
        assumeTrue("no dbus-daemon", tool != null)
        daemon = ProcessBuilder(tool, "--session", "--address=$address", "--nofork", "--nopidfile").redirectErrorStream(true).start()
        val until = System.nanoTime() + 5_000_000_000L
        while (!socket.exists() && System.nanoTime() < until) Thread.sleep(20)
    }

    fun connect() = Bus(SocketWire(socket))

    fun run(vararg command: String): String {
        assumeTrue("no ${command[0]}", File("/usr/bin/${command[0]}").canExecute())
        val p = ProcessBuilder(*command).redirectErrorStream(true).apply { environment()["DBUS_SESSION_BUS_ADDRESS"] = address }.start()
        return p.inputStream.bufferedReader().readText().also { p.waitFor() }
    }

    override fun close() {
        daemon.destroy()
        dir.deleteRecursively()
    }
}

private class SocketWire(
    path: File,
) : Wire {
    private val channel = SocketChannel.open(UnixDomainSocketAddress.of(path.path))

    override val input =
        object : InputStream() {
            override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }

            override fun read(
                b: ByteArray,
                off: Int,
                len: Int,
            ) = channel.read(ByteBuffer.wrap(b, off, len))
        }

    override val output =
        object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(
                b: ByteArray,
                off: Int,
                len: Int,
            ) {
                val all = ByteBuffer.wrap(b, off, len)
                while (all.hasRemaining()) channel.write(all)
            }
        }

    override fun close() = channel.close()
}

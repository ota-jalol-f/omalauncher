package dev.omalauncher.wayland

import java.util.concurrent.atomic.AtomicBoolean

internal fun androidFormat(drm: Int): Int? =
    when (drm) {
        DmabufFormat.ARGB.code, DmabufFormat.XRGB.code -> 5
        DmabufFormat.ABGR.code -> 1
        DmabufFormat.XBGR.code -> 2
        else -> null
    }

class HardwareBuffers(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = IFACE

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val answerId = args.newId()
                val width = args.int()
                val height = args.int()
                val format = androidFormat(args.uint())
                val compressed = args.uint() != 0
                val frame = if (format == null || width !in 1..MAX_SIZE || height !in 1..MAX_SIZE) 0L else GpuFrames.frameCreate(width, height, format, compressed)
                client.register(HardwareBufferAnswer(client, answerId, frame)).tell()
            }
        }
    }

    companion object {
        const val IFACE = "oma_hardware_buffers_v1"
        private const val MAX_SIZE = 16384
    }
}

class HardwareBufferAnswer(
    client: Client,
    id: Int,
    private val frame: Long,
) : Resource(client, id, 1) {
    override val iface = "oma_hardware_buffer_v1"

    fun tell() {
        if (frame == 0L) return send(event(1))
        val layout = LongArray(2)
        val fd = GpuFrames.frameShare(frame, layout)
        if (fd < 0) return send(event(1))
        send(event(0).fd(fd, close = true).uint(0).uint(layout[0].toInt()).uint((layout[1] ushr 32).toInt()).uint(layout[1].toInt()))
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }

    override fun onDestroy() {
        if (frame != 0L) GpuFrames.frameFree(frame)
    }
}

class HardwareWlBuffer(
    client: Client,
    id: Int,
    override val width: Int,
    override val height: Int,
    val opaque: Boolean,
    val frame: Long,
) : Resource(client, id, 1),
    ClientBuffer {
    override val iface = "wl_buffer"

    private val gone = AtomicBoolean()

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }

    fun release() {
        if (client.alive && !gone.get()) send(event(0))
    }

    override fun onDestroy() {
        if (gone.compareAndSet(false, true) && frame != 0L) GpuFrames.frameFree(frame)
    }
}

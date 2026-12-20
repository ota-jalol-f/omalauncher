package dev.omalauncher.wayland

import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

internal enum class DmabufFormat(
    val code: Int,
    val bgra: Boolean,
    val opaque: Boolean,
) {
    ABGR(0x34324241, bgra = false, opaque = false),
    XBGR(0x34324258, bgra = false, opaque = true),
    ARGB(0x34325241, bgra = true, opaque = false),
    XRGB(0x34325258, bgra = true, opaque = true),
    ;

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code }

        const val QCOM_COMPRESSED = 0x0500000000000001L

        val offered = entries.filter { !it.bgra }.flatMap { listOf(it to QCOM_COMPRESSED, it to 0L) }

        fun table(): ByteArray {
            val out = ByteBuffer.allocate(offered.size * 16).order(ByteOrder.LITTLE_ENDIAN)
            for ((f, modifier) in offered) out.putInt(f.code).putInt(0).putLong(modifier)
            return out.array()
        }
    }
}

internal fun indices(count: Int): IntArray = IntArray((count + 1) / 2) { i -> (2 * i) or ((if (2 * i + 1 < count) 2 * i + 1 else 0) shl 16) }

class DmabufResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_linux_dmabuf_v1"

    init {
        if (version < 4) {
            for ((f, modifier) in DmabufFormat.offered) {
                if (version >= 3) send(event(1).uint(f.code).uint((modifier ushr 32).toInt()).uint(modifier.toInt())) else if (modifier == 0L) send(event(0).uint(f.code))
            }
        }
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> client.register(DmabufParams(client, args.newId(), version))
            2, 3 -> client.register(DmabufFeedback(client, args.newId(), version)).announce()
        }
    }
}

class DmabufFeedback(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_linux_dmabuf_feedback_v1"

    fun announce() {
        val formats = DmabufFormat.offered.size
        send(event(1).fd(table).uint(formats * 16))
        send(event(2).ints(RENDER_NODE))
        send(event(4).ints(RENDER_NODE))
        send(event(6).uint(0))
        send(event(5).shorts(indices(formats), formats))
        send(event(3))
        send(event(0))
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }

    companion object {
        val table by lazy { GpuFrames.tableFile(DmabufFormat.table()) }
        private val RENDER_NODE = intArrayOf((226 shl 8) or 128, 0)
    }
}

class DmabufParams(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = IFACE

    private var fd = -1
    private var offset = 0
    private var stride = 0
    private var modifier = 0L
    private var used = false

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            ADD -> {
                val added = args.fd()
                val plane = args.uint()
                offset = args.int()
                stride = args.int()
                modifier = (args.uint().toLong() shl 32) or (args.uint().toLong() and 0xffffffffL)
                if (used || plane != 0 || fd >= 0) {
                    if (added >= 0) Native.close(added)
                    return client.postError(id, if (used) 0 else if (plane != 0) 1 else 2, "one plane at a time")
                }
                fd = added
            }
            2 -> create(0, args.int(), args.int(), args.uint())
            3 -> create(args.newId(), args.int(), args.int(), args.uint())
        }
    }

    private fun create(
        newId: Int,
        width: Int,
        height: Int,
        code: Int,
    ) {
        if (used || fd < 0) return client.postError(id, if (used) 0 else 3, "no buffer to make")
        used = true
        val format = DmabufFormat.of(code)
        val taken = fd
        fd = -1
        val frame = if (format == null) 0L else GpuFrames.frameOf(taken, width, height)
        if (frame != 0L) {
            Native.close(taken)
            val known = client.register(HardwareWlBuffer(client, if (newId == 0) client.newServerId() else newId, width, height, format!!.opaque, frame))
            if (newId == 0) send(event(0).uint(known.id))
            return
        }
        val memory =
            if (format == null || modifier != 0L || width <= 0 || height <= 0 || stride < width.toLong() * 4) {
                Native.close(taken)
                0L
            } else {
                GpuFrames.bufferImport(taken, width, height, offset, stride, format.bgra)
            }
        if (memory == 0L) {
            Log.w("dmabuf", "can't use a ${width}x$height buffer of format $code, modifier $modifier")
            send(event(1))
            if (newId != 0) client.register(HardwareWlBuffer(client, newId, width, height, false, 0L))
            return
        }
        val buffer = DmabufBuffer(client, if (newId == 0) client.newServerId() else newId, width, height, format!!.opaque, memory)
        client.register(buffer)
        if (newId == 0) send(event(0).uint(buffer.id))
    }

    override fun onDestroy() {
        if (fd >= 0) Native.close(fd)
        fd = -1
    }

    companion object {
        const val IFACE = "zwp_linux_buffer_params_v1"
        const val ADD = 1
    }
}

class DmabufBuffer(
    client: Client,
    id: Int,
    override val width: Int,
    override val height: Int,
    val opaque: Boolean,
    private val memory: Long,
) : Resource(client, id, 1),
    ClientBuffer {
    override val iface = "wl_buffer"

    private val refs = AtomicInteger(1)

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }

    fun ref() {
        refs.incrementAndGet()
    }

    fun unref() {
        if (refs.decrementAndGet() == 0) GpuFrames.bufferFree(memory)
    }

    fun moveTo(store: GpuStore) = synchronized(store) { store.ptr != 0L && GpuFrames.storeTake(store.ptr, memory) }

    fun release() {
        if (client.alive) send(event(0))
    }

    override fun onDestroy() = unref()
}

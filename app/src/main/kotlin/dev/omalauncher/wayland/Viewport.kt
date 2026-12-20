package dev.omalauncher.wayland

class Viewporter(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_viewporter"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val newId = args.newId()
                val surface = client.get<Surface>(args.obj()) ?: return
                if (surface.viewport != null) return client.postError(id, 0, "the surface has a viewport")
                surface.viewport = client.register(Viewport(client, newId, surface))
            }
        }
    }
}

data class SourceRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
)

data class ViewState(
    val source: SourceRect? = null,
    val width: Int = 0,
    val height: Int = 0,
)

class Viewport(
    client: Client,
    id: Int,
    private val surface: Surface,
) : Resource(client, id, 1) {
    override val iface = "wp_viewport"

    var pending = ViewState()
        private set

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val (x, y, w, h) = FloatArray(4) { args.fixed() }
                when {
                    x == -1f && y == -1f && w == -1f && h == -1f -> pending = pending.copy(source = null)
                    x < 0 || y < 0 || w <= 0 || h <= 0 -> client.postError(id, 0, "bad source $x,$y ${w}x$h")
                    else -> pending = pending.copy(source = SourceRect(x, y, w, h))
                }
            }
            2 -> {
                val w = args.int()
                val h = args.int()
                when {
                    w == -1 && h == -1 -> pending = pending.copy(width = 0, height = 0)
                    w <= 0 || h <= 0 -> client.postError(id, 0, "bad size ${w}x$h")
                    else -> pending = pending.copy(width = w, height = h)
                }
            }
        }
    }

    override fun onDestroy() {
        pending = ViewState()
        if (surface.viewport === this) surface.viewport = null
    }
}

class FractionalScaleManager(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_fractional_scale_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val newId = args.newId()
                args.obj()
                client.register(FractionalScale(client, newId)).tell()
            }
        }
    }
}

class FractionalScale(
    client: Client,
    id: Int,
) : Resource(client, id, 1) {
    override val iface = "wp_fractional_scale_v1"

    fun tell() = send(event(0).uint(Math.round(client.server.output.factor * UNIT)))

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }

    private companion object {
        const val UNIT = 120
    }
}

class SinglePixelManager(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_single_pixel_buffer_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val newId = args.newId()
                val (r, g, b, a) = IntArray(4) { args.uint() ushr 24 }
                client.register(SinglePixelBuffer(client, newId, (a shl 24) or (b shl 16) or (g shl 8) or r))
            }
        }
    }
}

class SinglePixelBuffer(
    client: Client,
    id: Int,
    val pixel: Int,
) : Resource(client, id, 1),
    ClientBuffer {
    override val iface = "wl_buffer"
    override val width = 1
    override val height = 1

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }
}

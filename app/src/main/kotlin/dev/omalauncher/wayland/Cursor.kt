package dev.omalauncher.wayland

sealed interface Cursor {
    data object Default : Cursor

    data object Hidden : Cursor

    data class Named(
        val shape: CursorShape,
    ) : Cursor

    class Picture(
        val surface: Surface,
        val hotX: Int,
        val hotY: Int,
    ) : Cursor
}

enum class CursorShape {
    DEFAULT, CONTEXT_MENU, HELP, POINTER, PROGRESS, WAIT, CELL, CROSSHAIR, TEXT, VERTICAL_TEXT, ALIAS, COPY, MOVE, NO_DROP, NOT_ALLOWED, GRAB, GRABBING,
    E_RESIZE, N_RESIZE, NE_RESIZE, NW_RESIZE, S_RESIZE, SE_RESIZE, SW_RESIZE, W_RESIZE, EW_RESIZE, NS_RESIZE, NESW_RESIZE, NWSE_RESIZE,
    COL_RESIZE, ROW_RESIZE, ALL_SCROLL, ZOOM_IN, ZOOM_OUT,
    ;

    companion object {
        fun of(wire: Int) = entries.getOrNull(wire - 1)
    }
}

class CursorSurface : SurfaceRole {
    var onChange: () -> Unit = {}

    override fun onCommit() = onChange()
}

class CursorShapeManager(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_cursor_shape_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> client.register(CursorShapeDevice(client, args.newId(), version, forPointer = true))
            2 -> client.register(CursorShapeDevice(client, args.newId(), version, forPointer = false))
        }
    }
}

class CursorShapeDevice(
    client: Client,
    id: Int,
    version: Int,
    private val forPointer: Boolean,
) : Resource(client, id, version) {
    override val iface = "wp_cursor_shape_device_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                args.uint()
                val shape = CursorShape.of(args.uint()) ?: return client.postError(id, 1, "no such cursor")
                if (forPointer) client.server.input.setCursor(client, Cursor.Named(shape))
            }
        }
    }
}

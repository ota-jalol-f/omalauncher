package dev.omalauncher.wayland

class PointerConstraints(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_pointer_constraints_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1, 2 -> {
                val newId = args.newId()
                val surface = client.get<Surface>(args.obj()) ?: return
                args.obj()
                args.obj()
                val once = args.uint() == ONESHOT
                val server = client.server
                if (server.input.holds.any { it.surface === surface }) return client.postError(id, 1, "the surface has a constraint")
                server.input.addHold(client.register(PointerHold(client, newId, surface, locks = opcode == 1, once)))
            }
        }
    }

    private companion object {
        const val ONESHOT = 1
    }
}

class PointerHold(
    client: Client,
    id: Int,
    val surface: Surface,
    val locks: Boolean,
    private val once: Boolean,
) : Resource(client, id, 1) {
    override val iface = if (locks) "zwp_locked_pointer_v1" else "zwp_confined_pointer_v1"

    var active = false
        private set
    private var spent = false

    fun activate(on: Boolean) {
        if (on == active || (on && spent)) return
        active = on
        if (!on && once) spent = true
        send(event(if (on) 0 else 1))
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }

    override fun onDestroy() = client.server.input.removeHold(this)
}

class RelativePointerManager(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_relative_pointer_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> client.register(RelativePointer(client, args.newId()))
        }
    }
}

class RelativePointer(
    client: Client,
    id: Int,
) : Resource(client, id, 1) {
    override val iface = "zwp_relative_pointer_v1"

    fun motion(
        micros: Long,
        dx: Float,
        dy: Float,
    ) = send(event(0).uint((micros ushr 32).toInt()).uint(micros.toInt()).fixed(dx).fixed(dy).fixed(dx).fixed(dy))

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }
}

package dev.omalauncher.wayland

class TextInputManager(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_text_input_manager_v3"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> client.server.input.addTextInput(client.register(TextInput(client, args.newId(), version)))
        }
    }
}

/** foot reports the terminal's cursor cell as its text input's cursor rectangle. */
class TextInput(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_text_input_v3"

    private var pendingEnabled: Boolean? = null
    private var pendingCursor: IntArray? = null
    private var commits = 0

    var enabled = false
        private set

    var cursor: IntArray? = null
        private set

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                pendingEnabled = true
                pendingCursor = null
            }
            2 -> pendingEnabled = false
            6 -> pendingCursor = intArrayOf(args.int(), args.int(), args.int(), args.int())
            7 -> {
                commits++
                val was = enabled
                pendingEnabled?.let { enabled = it }
                // text-input-v3: enabling resets the state, the cursor rectangle with it.
                cursor =
                    when {
                        !enabled -> null
                        pendingEnabled == true -> pendingCursor
                        else -> pendingCursor ?: cursor
                    }
                pendingEnabled = null
                pendingCursor = null
                if (enabled || was) client.server.input.textFieldChanged(client, enabled)
            }
        }
    }

    fun enter(surface: Surface) = send(event(0).obj(surface.id))

    fun commit(text: String) {
        send(event(3).string(text))
        send(event(5).uint(commits))
    }

    override fun onDestroy() {
        if (!enabled) return
        enabled = false
        client.server.input.textFieldChanged(client, false)
    }

    fun leave(surface: Surface) {
        send(event(1).obj(surface.id))
        cursor = null
    }
}

class TextInputManagerV1(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_text_input_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) client.register(TextInputV1(client, args.newId(), version))
    }
}

class TextInputV1(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_text_input_v1"

    var active: Surface? = null
        private set
    private var state = 0

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        val input = client.server.input
        when (opcode) {
            0 -> {
                args.obj()
                val surface = client.get<Surface>(args.obj()) ?: return
                active = surface
                send(event(0).obj(surface.id))
                input.textFieldChanged(client, true)
            }
            1 -> deactivate()
            2 -> input.inputPanelAsked(client)
            9 -> state = args.uint()
        }
    }

    fun commit(text: String) = send(event(7).uint(state).string(text))

    private fun deactivate() {
        if (active == null) return
        send(event(1))
        forget()
    }

    private fun forget() {
        if (active == null) return
        active = null
        client.server.input.textFieldChanged(client, false)
    }

    override fun onDestroy() = forget()
}

package dev.omalauncher.wayland

import java.util.UUID

class Activation(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "xdg_activation_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> client.register(ActivationToken(client, args.newId()))
            2 -> {
                val token = args.string() ?: return
                val surface = client.get<Surface>(args.obj()) ?: return
                if (client.server.tokens.remove(token)) client.server.toplevelOf(surface)?.let(client.server.windowManager::toplevelActivated)
            }
        }
    }
}

class ActivationToken(
    client: Client,
    id: Int,
) : Resource(client, id, 1) {
    override val iface = "xdg_activation_token_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            3 -> {
                val token = UUID.randomUUID().toString()
                client.server.tokens.run {
                    if (size >= KEPT) remove(first())
                    add(token)
                }
                send(event(0).string(token))
            }
            4 -> destroy()
        }
    }

    private companion object {
        const val KEPT = 64
    }
}

class IdleInhibitManager(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_idle_inhibit_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val newId = args.newId()
                val surface = client.get<Surface>(args.obj()) ?: return
                client.register(IdleInhibitor(client, newId, client.server.toplevelOf(surface)))
            }
        }
    }
}

class IdleInhibitor(
    client: Client,
    id: Int,
    private val window: XdgToplevel?,
) : Resource(client, id, 1) {
    override val iface = "zwp_idle_inhibitor_v1"

    init {
        window?.run { awake += 1 }
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }

    override fun onDestroy() {
        window?.run { awake -= 1 }
    }
}

class ShortcutsInhibitManager(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_keyboard_shortcuts_inhibit_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val newId = args.newId()
                val surface = client.get<Surface>(args.obj()) ?: return
                client.register(ShortcutsInhibitor(client, newId, client.server.toplevelOf(surface)))
            }
        }
    }
}

class ShortcutsInhibitor(
    client: Client,
    id: Int,
    private val window: XdgToplevel?,
) : Resource(client, id, 1) {
    override val iface = "zwp_keyboard_shortcuts_inhibitor_v1"

    init {
        window?.run { wantsShortcuts += 1 }
        send(event(0))
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }

    override fun onDestroy() {
        window?.run { wantsShortcuts -= 1 }
    }
}

class XdgOutputManager(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zxdg_output_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val newId = args.newId()
                val output = client.get<OutputResource>(args.obj()) ?: return
                client.register(XdgOutput(client, newId, version, output)).tell()
            }
        }
    }
}

class XdgOutput(
    client: Client,
    id: Int,
    version: Int,
    private val output: OutputResource,
) : Resource(client, id, version) {
    override val iface = "zxdg_output_v1"

    private var named = false

    fun tell() {
        val o = client.server.output
        send(event(0).int(0).int(0))
        send(event(1).int(Math.round(o.widthPx / o.factor)).int(Math.round(o.heightPx / o.factor)))
        if (version >= 2 && !named) {
            named = true
            send(event(3).string(OutputResource.NAME))
            send(event(4).string(OutputResource.DESCRIPTION))
        }
        if (version < 3) send(event(2)) else output.done()
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }
}

class Presentation(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_presentation"

    init {
        send(event(0).uint(CLOCK_MONOTONIC))
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val surface = client.get<Surface>(args.obj())
                val callback = args.newId()
                if (surface == null) client.send(Event(1, 1).uint(callback)) else surface.askPresented(callback)
            }
        }
    }

    private companion object {
        const val CLOCK_MONOTONIC = 1
    }
}

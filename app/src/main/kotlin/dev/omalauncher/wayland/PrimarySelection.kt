package dev.omalauncher.wayland

class PrimarySelection(
    private val server: WaylandServer,
) {
    private var source: PrimarySource? = null

    fun set(source: PrimarySource?) {
        if (source === this.source) return
        this.source?.let { it.send(it.event(1)) }
        this.source = source
        offerToFocus()
    }

    fun sourceDestroyed(source: PrimarySource) {
        if (this.source !== source) return
        this.source = null
        offerToFocus()
    }

    private fun offerToFocus() = server.input.keyboardFocus?.let { offer(it.client) }

    fun offer(client: Client) {
        val source = source
        for (d in client.all(PrimaryDevice::class.java)) {
            if (source == null) {
                d.send(d.event(1).obj(0))
                continue
            }
            val offer = client.register(PrimaryOffer(client, client.newServerId(), source))
            d.send(d.event(0).int(offer.id))
            for (m in source.mimes) offer.send(offer.event(0).string(m))
            d.send(d.event(1).obj(offer.id))
        }
    }

    fun receive(
        offered: PrimarySource,
        mime: String?,
        fd: Int,
    ) = if (offered === source) offered.send(offered.event(0).string(mime).fd(fd, close = true)) else Native.close(fd)
}

class PrimaryDeviceManager(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zwp_primary_selection_device_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> client.register(PrimarySource(client, args.newId()))
            1 -> {
                client.register(PrimaryDevice(client, args.newId()))
                if (client.server.input.keyboardFocus?.client === client) client.server.primary.offer(client)
            }
            2 -> destroy()
        }
    }
}

class PrimarySource(
    client: Client,
    id: Int,
) : Resource(client, id, 1) {
    override val iface = "zwp_primary_selection_source_v1"

    val mimes = LinkedHashSet<String>()

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> args.string()?.let { mimes += it }
            1 -> destroy()
        }
    }

    override fun onDestroy() = client.server.primary.sourceDestroyed(this)
}

class PrimaryDevice(
    client: Client,
    id: Int,
) : Resource(client, id, 1) {
    override val iface = "zwp_primary_selection_device_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> client.server.primary.set(args.obj().takeIf { it != 0 }?.let { client.get<PrimarySource>(it) ?: return })
            1 -> destroy()
        }
    }
}

class PrimaryOffer(
    client: Client,
    id: Int,
    private val source: PrimarySource,
) : Resource(client, id, 1) {
    override val iface = "zwp_primary_selection_offer_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> {
                val mime = args.string()
                val fd = args.fd()
                if (fd >= 0) client.server.primary.receive(source, mime, fd)
            }
            1 -> destroy()
        }
    }
}

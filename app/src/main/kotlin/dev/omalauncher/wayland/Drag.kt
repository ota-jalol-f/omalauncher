package dev.omalauncher.wayland

import android.os.SystemClock

class Drag(
    private val server: WaylandServer,
    private val source: DataSource?,
    private val origin: Client,
    val icon: Surface?,
) {
    private var target: Surface? = null
    private var offer: DragOffer? = null

    private fun now() = SystemClock.uptimeMillis().toInt()

    private fun devices(surface: Surface) = surface.client.all(DataDevice::class.java)

    fun motion(
        surface: Surface?,
        x: Float,
        y: Float,
    ) {
        val over = surface?.takeIf { !it.destroyed && (source != null || it.client === origin) }
        if (over === target) {
            over?.let { s -> devices(s).forEach { it.send(it.event(3).uint(now()).fixed(x).fixed(y)) } }
            return
        }
        leave()
        target = over ?: return
        val serial = server.nextSerial()
        for (d in devices(over)) {
            val made = source?.let { DragOffer(over.client, over.client.newServerId(), d.version, it, this).also(over.client::register) }
            if (made != null) {
                offer = made
                d.send(d.event(0).int(made.id))
                for (m in source.mimes) made.send(made.event(0).string(m))
                if (made.version >= 3) made.send(made.event(1).uint(source.actions))
            }
            d.send(d.event(1).uint(serial).obj(over.id).fixed(x).fixed(y).obj(made?.id ?: 0))
        }
    }

    private fun leave() {
        leaveTarget()
        source?.target(null)
    }

    private fun leaveTarget() {
        target?.takeIf { !it.destroyed }?.let { s -> devices(s).forEach { it.send(it.event(2)) } }
        target = null
        offer = null
    }

    fun carries(source: DataSource) = this.source === source

    fun sourceGone() = leaveTarget()

    fun drop() {
        val to = target?.takeIf { !it.destroyed }
        val taken = offer
        if (to == null || (source != null && taken?.accepted != true)) return cancel()
        devices(to).forEach { it.send(it.event(4)) }
        source?.dropped()
        taken?.drop()
        target = null
    }

    fun cancel() {
        leave()
        source?.cancel()
    }

    fun accepts(
        offer: DragOffer,
        mime: String?,
    ) {
        if (offer === this.offer) source?.target(mime)
    }

    fun surfaceDestroyed(surface: Surface) {
        if (surface !== target) return
        target = null
        offer = null
        source?.target(null)
    }
}

class DragOffer(
    client: Client,
    id: Int,
    version: Int,
    private val source: DataSource,
    private val drag: Drag,
) : Resource(client, id, version) {
    override val iface = "wl_data_offer"

    private var mime: String? = null
    private var action = 0
    private var dropped = false
    private var finished = false

    val accepted get() = mime != null && (version < 3 || source.version < 3 || action != 0)

    fun drop() {
        dropped = true
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> {
                args.uint()
                mime = args.string()
                drag.accepts(this, mime)
            }
            1 -> {
                val wanted = args.string()
                val fd = args.fd()
                if (fd < 0) return
                if (source.cancelled) Native.close(fd) else source.send(source.event(1).string(wanted).fd(fd, close = true))
            }
            2 -> destroy()
            3 -> finish()
            4 -> choose(args.uint(), args.uint())
        }
    }

    private fun finish() {
        if (finished || !dropped) return
        finished = true
        source.finished()
    }

    private fun choose(
        able: Int,
        preferred: Int,
    ) {
        val common = able and source.actions
        val next = if (preferred and common != 0) preferred else common.takeLowestOneBit()
        if (next == action) return
        action = next
        send(event(2).uint(next))
        source.action(next)
    }

    override fun onDestroy() {
        if (!dropped || finished) return
        if (version >= 3) {
            finished = true
            source.cancel()
        } else {
            finish()
        }
    }
}

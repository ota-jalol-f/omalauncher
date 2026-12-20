package dev.omalauncher.wayland

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

data class Geometry(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
)

sealed interface WindowAsk {
    data object Fullscreen : WindowAsk

    data object LeaveFullscreen : WindowAsk

    data object Maximize : WindowAsk

    data object Unmaximize : WindowAsk

    data object Minimize : WindowAsk

    data object Move : WindowAsk

    data class Resize(
        val left: Boolean,
        val top: Boolean,
        val right: Boolean,
        val bottom: Boolean,
    ) : WindowAsk

    data class Menu(
        val x: Int,
        val y: Int,
    ) : WindowAsk
}

data class Placement(
    val anchorRect: Geometry = Geometry(0, 0, 1, 1),
    val width: Int = 1,
    val height: Int = 1,
    val anchor: Int = 0,
    val gravity: Int = 0,
    val offsetX: Int = 0,
    val offsetY: Int = 0,
    val adjust: Int = 0,
) {
    fun within(area: Geometry?): Geometry {
        if (area == null) return Geometry(x(anchor, gravity, offsetX), y(anchor, gravity, offsetY), width, height)
        val right = area.x + area.width
        val bottom = area.y + area.height
        var x = x(anchor, gravity, offsetX)
        var y = y(anchor, gravity, offsetY)
        var w = width
        var h = height
        if (adjust and FLIP_X != 0 && (x < area.x || x + w > right)) {
            val flipped = x(mirrored(anchor, LEFTS, RIGHTS), mirrored(gravity, LEFTS, RIGHTS), -offsetX)
            if (flipped >= area.x && flipped + w <= right) x = flipped
        }
        if (adjust and FLIP_Y != 0 && (y < area.y || y + h > bottom)) {
            val flipped = y(mirrored(anchor, TOPS, BOTTOMS), mirrored(gravity, TOPS, BOTTOMS), -offsetY)
            if (flipped >= area.y && flipped + h <= bottom) y = flipped
        }
        if (adjust and SLIDE_X != 0) x = slid(x, w, area.x, right)
        if (adjust and SLIDE_Y != 0) y = slid(y, h, area.y, bottom)
        if (adjust and RESIZE_X != 0) {
            val end = minOf(x + w, right)
            x = maxOf(x, area.x)
            w = maxOf(1, end - x)
        }
        if (adjust and RESIZE_Y != 0) {
            val end = minOf(y + h, bottom)
            y = maxOf(y, area.y)
            h = maxOf(1, end - y)
        }
        return Geometry(x, y, w, h)
    }

    private fun slid(
        at: Int,
        size: Int,
        start: Int,
        end: Int,
    ) = maxOf(start, minOf(at, end - size))

    private fun x(
        anchor: Int,
        gravity: Int,
        offset: Int,
    ): Int {
        val r = anchorRect
        val at = if (anchor in LEFTS) r.x else if (anchor in RIGHTS) r.x + r.width else r.x + r.width / 2
        return offset + if (gravity in LEFTS) at - width else if (gravity in RIGHTS) at else at - width / 2
    }

    private fun y(
        anchor: Int,
        gravity: Int,
        offset: Int,
    ): Int {
        val r = anchorRect
        val at = if (anchor in TOPS) r.y else if (anchor in BOTTOMS) r.y + r.height else r.y + r.height / 2
        return offset + if (gravity in TOPS) at - height else if (gravity in BOTTOMS) at else at - height / 2
    }

    private fun mirrored(
        edge: Int,
        one: List<Int>,
        other: List<Int>,
    ) = one.indexOf(edge).takeIf { it >= 0 }?.let(other::get) ?: other.indexOf(edge).takeIf { it >= 0 }?.let(one::get) ?: edge

    companion object {
        private val TOPS = listOf(1, 5, 7)
        private val BOTTOMS = listOf(2, 6, 8)
        private val LEFTS = listOf(3, 5, 6)
        private val RIGHTS = listOf(4, 7, 8)
        const val SLIDE_X = 1
        const val SLIDE_Y = 2
        const val FLIP_X = 4
        const val FLIP_Y = 8
        const val RESIZE_X = 16
        const val RESIZE_Y = 32
    }
}

class XdgWmBase(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "xdg_wm_base"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> client.register(XdgPositioner(client, args.newId(), version))
            2 -> {
                val newId = args.newId()
                val surface = client.get<Surface>(args.obj()) ?: return
                client.register(XdgSurface(client, newId, version, surface))
            }
            3 -> Unit // pong
        }
    }
}

class XdgPositioner(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "xdg_positioner"

    var placement = Placement()
        private set

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        placement =
            when (opcode) {
                0 -> return destroy()
                1 -> placement.copy(width = args.int(), height = args.int())
                2 -> placement.copy(anchorRect = Geometry(args.int(), args.int(), args.int(), args.int()))
                3 -> placement.copy(anchor = args.uint())
                4 -> placement.copy(gravity = args.uint())
                5 -> placement.copy(adjust = args.uint())
                6 -> placement.copy(offsetX = args.int(), offsetY = args.int())
                else -> return
            }
    }
}

class XdgSurface(
    client: Client,
    id: Int,
    version: Int,
    val surface: Surface,
) : Resource(client, id, version),
    SurfaceRole {
    override val iface = "xdg_surface"

    var toplevel: XdgToplevel? = null
    var popup: XdgPopup? = null

    var geometry: Geometry? = null
        private set
    private var pendingGeometry: Geometry? = null

    var initialCommitDone = false
    var mapped = false

    init {
        surface.role = this
    }

    val effectiveGeometry: Geometry
        get() = geometry ?: Geometry(0, 0, surface.width, surface.height)

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> toplevel = client.register(XdgToplevel(client, args.newId(), version, this))
            2 -> {
                val newId = args.newId()
                val parent = client.get<XdgSurface>(args.obj())
                val positioner = client.get<XdgPositioner>(args.obj()) ?: return
                popup = client.register(XdgPopup(client, newId, version, this, parent, positioner.placement))
            }
            3 -> pendingGeometry = Geometry(args.int(), args.int(), args.int(), args.int())
            4 -> Unit // ack_configure
        }
    }

    fun sendConfigure() = send(event(0).uint(client.server.nextSerial()))

    override fun onCommit() {
        pendingGeometry?.let { geometry = it }
        if (!initialCommitDone) {
            initialCommitDone = true
            toplevel?.let {
                client.server.windowManager.toplevelCreated(it)
                it.created()
            }
            popup?.configure()
            return
        }
        val hasContent = surface.hasContent
        if (hasContent && !mapped) {
            mapped = true
            popup?.let { client.server.popups += it }
        } else if (!hasContent && mapped) {
            mapped = false
            initialCommitDone = false
            // xdg-shell: a client unmapped by a null buffer waits for a configure before mapping again.
            toplevel?.forgetConfigure()
            toplevel?.let { client.server.windowManager.toplevelDestroyed(it) }
            popup?.let { client.server.popups -= it }
        }
    }

    override fun onDestroy() {
        if (surface.role === this) surface.role = null
    }
}

class XdgToplevel(
    client: Client,
    id: Int,
    version: Int,
    val xdg: XdgSurface,
) : Resource(client, id, version) {
    override val iface = "xdg_toplevel"

    var title by mutableStateOf("")
        private set
    var appId by mutableStateOf("")
        private set

    private var configuredWidth = -1
    private var configuredHeight = -1
    private var configuredStates = emptyList<Int>()
    private var owed = false
    private val early = ArrayList<WindowAsk>()

    var fullscreen by mutableStateOf(false)
    var maximized = false
    var awake by mutableIntStateOf(0)
    var wantsShortcuts by mutableIntStateOf(0)

    @Volatile
    var renderer: WindowRenderer? = null

    val surface get() = xdg.surface

    private var largest = 0 to 0
    private var smallest = 0 to 0

    val fixedSize get() = largest.takeIf { it == smallest && it.first > 0 && it.second > 0 }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            2 -> title = args.string().orEmpty()
            4 -> {
                args.obj()
                args.uint()
                ask(WindowAsk.Menu(args.int(), args.int()))
            }
            5 -> ask(WindowAsk.Move)
            6 -> {
                args.obj()
                args.uint()
                val edges = args.uint()
                ask(WindowAsk.Resize(left = edges and 4 != 0, top = edges and 1 != 0, right = edges and 8 != 0, bottom = edges and 2 != 0))
            }
            3 -> appId = args.string().orEmpty()
            7 -> largest = args.int() to args.int()
            8 -> smallest = args.int() to args.int()
            9 -> ask(WindowAsk.Maximize, waitsForConfigure = true)
            10 -> ask(WindowAsk.Unmaximize, waitsForConfigure = true)
            11 -> ask(WindowAsk.Fullscreen, waitsForConfigure = true)
            12 -> ask(WindowAsk.LeaveFullscreen, waitsForConfigure = true)
            13 -> ask(WindowAsk.Minimize)
        }
    }

    private fun ask(
        what: WindowAsk,
        waitsForConfigure: Boolean = false,
    ) {
        owed = owed || waitsForConfigure
        if (xdg.initialCommitDone) client.server.windowManager.toplevelAsked(this, what) else early += what
    }

    fun created() {
        early.forEach { client.server.windowManager.toplevelAsked(this, it) }
        early.clear()
    }

    fun popupArea(): Geometry? {
        if (configuredWidth <= 0 || configuredHeight <= 0) return null
        val g = xdg.effectiveGeometry
        return Geometry(0, 0, maxOf(g.width, configuredWidth), maxOf(g.height, configuredHeight))
    }

    fun configure(
        width: Int,
        height: Int,
        active: Boolean,
        force: Boolean = false,
    ) {
        val states =
            buildList {
                if (active) add(4) // activated
                if (fullscreen) add(2)
                if (version >= 2) addAll(listOf(5, 6, 7, 8)) // tiled on all edges
                if (maximized || version < 2) add(1) // maximized: best "don't draw shadows" hint for v1 clients
            }
        if (!force && !owed && width == configuredWidth && height == configuredHeight && states == configuredStates) return
        owed = false
        configuredWidth = width
        configuredHeight = height
        configuredStates = states
        send(event(0).int(width).int(height).ints(states.toIntArray()))
        xdg.sendConfigure()
    }

    fun forgetConfigure() {
        configuredWidth = -1
    }

    fun close() = send(event(1))

    override fun onDestroy() {
        client.server.windowManager.toplevelDestroyed(this)
        if (xdg.toplevel === this) xdg.toplevel = null
    }
}

class XdgPopup(
    client: Client,
    id: Int,
    version: Int,
    val xdg: XdgSurface,
    val parent: XdgSurface?,
    private var placement: Placement,
) : Resource(client, id, version) {
    override val iface = "xdg_popup"

    var position = placed()
        private set

    var grabbed = false
        private set

    val surface get() = xdg.surface

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> grabbed = true
            2 -> {
                val positioner = client.get<XdgPositioner>(args.obj()) ?: return
                val token = args.uint()
                placement = positioner.placement
                position = placed()
                send(event(2).uint(token))
                configure()
            }
        }
    }

    private fun placed(): Geometry {
        val area = parent?.let { client.server.toplevelOf(it.surface) }?.popupArea() ?: return placement.within(null)
        var x = 0
        var y = 0
        var above = parent.popup
        var hops = 0
        while (above != null && hops++ < MAX_NESTING) {
            x += above.position.x
            y += above.position.y
            above = above.parent?.popup
        }
        return placement.within(Geometry(area.x - x, area.y - y, area.width, area.height))
    }

    fun configure() {
        val p = position
        send(event(0).int(p.x).int(p.y).int(p.width).int(p.height))
        xdg.sendConfigure()
    }

    fun dismiss() = send(event(1))

    override fun onDestroy() {
        val window = parent?.let { client.server.toplevelOf(it.surface) }
        client.server.popups -= this
        if (xdg.popup === this) xdg.popup = null
        window?.renderer?.requestFrame()
    }
}

class DecorationManager(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "zxdg_decoration_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val deco = client.register(ToplevelDecoration(client, args.newId()))
                deco.sendMode()
            }
        }
    }
}

class ToplevelDecoration(
    client: Client,
    id: Int,
) : Resource(client, id, 1) {
    override val iface = "zxdg_toplevel_decoration_v1"

    fun sendMode() = send(event(0).uint(2))

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1, 2 -> sendMode()
        }
    }
}

/** KDE's server decoration protocol, the only one GTK3 (so wxWidgets too) asks for. */
class ServerDecorationManager(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "org_kde_kwin_server_decoration_manager"

    init {
        send(event(0).uint(SERVER_MODE)) // default_mode
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) client.register(ServerDecoration(client, args.newId())).sendMode() // create; the surface doesn't matter
    }

    companion object {
        const val SERVER_MODE = 2
    }
}

class ServerDecoration(
    client: Client,
    id: Int,
) : Resource(client, id, 1) {
    override val iface = "org_kde_kwin_server_decoration"

    fun sendMode(mode: Int = ServerDecorationManager.SERVER_MODE) = send(event(0).uint(mode))

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy() // release
            // request_mode: granted, as wlroots does. A header-bar window asks for client-side and, answered
            // server-side, asks again at once, forever.
            1 -> sendMode(args.uint())
        }
    }
}

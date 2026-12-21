package dev.omalauncher.wayland

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.ceil

private const val TAG = "wl.server"

internal const val MAX_NESTING = 32

internal const val MAX_CLIENTS = 256

data class OutputInfo(
    val widthPx: Int,
    val heightPx: Int,
    val factor: Float,
    val physicalWidthMm: Int,
    val physicalHeightMm: Int,
) {
    val scale = ceil(factor - 0.01f).toInt().coerceAtLeast(1)
}

interface WindowManagerHooks {
    fun toplevelCreated(toplevel: XdgToplevel)

    fun toplevelDestroyed(toplevel: XdgToplevel)

    fun toplevelAsked(
        toplevel: XdgToplevel,
        what: WindowAsk,
    )

    fun toplevelActivated(toplevel: XdgToplevel)

    fun textFieldChanged(editing: Boolean)

    fun inputPanelAsked()
}

class WaylandServer(
    private val socketPath: String,
    val windowManager: WindowManagerHooks,
    private val takesGpuFrames: () -> Boolean = { false },
) {
    val globals =
        listOf(
            Global("wl_compositor", 4, ::CompositorResource),
            Global("wl_subcompositor", 1, ::SubcompositorResource),
            Global("wl_shm", 1, ::ShmResource),
            Global("zwp_linux_dmabuf_v1", 4, ::DmabufResource) { takesGpuFrames() && GpuFrames.ready },
            Global(HardwareBuffers.IFACE, 1, ::HardwareBuffers) { takesGpuFrames() && GpuFrames.ready },
            Global("wl_output", 4, ::OutputResource),
            Global("wl_seat", 5, ::SeatResource),
            Global("wl_data_device_manager", 3, ::DataDeviceManager),
            Global("xdg_wm_base", 3, ::XdgWmBase),
            Global("zxdg_decoration_manager_v1", 1, ::DecorationManager),
            Global("zwp_text_input_manager_v3", 1, ::TextInputManager),
            Global("zwp_text_input_manager_v1", 1, ::TextInputManagerV1),
            Global("wp_cursor_shape_manager_v1", 1, ::CursorShapeManager),
            Global("wp_viewporter", 1, ::Viewporter),
            Global("wp_fractional_scale_manager_v1", 1, ::FractionalScaleManager),
            Global("wp_single_pixel_buffer_manager_v1", 1, ::SinglePixelManager),
            Global("wp_presentation", 1, ::Presentation),
            Global("zwp_primary_selection_device_manager_v1", 1, ::PrimaryDeviceManager),
            Global("zwp_pointer_constraints_v1", 1, ::PointerConstraints),
            Global("zwp_relative_pointer_manager_v1", 1, ::RelativePointerManager),
            Global("xdg_activation_v1", 1, ::Activation),
            Global("zwp_idle_inhibit_manager_v1", 1, ::IdleInhibitManager),
            Global("zwp_keyboard_shortcuts_inhibit_manager_v1", 1, ::ShortcutsInhibitManager),
            Global("zxdg_output_manager_v1", 3, ::XdgOutputManager),
            Global("org_kde_kwin_server_decoration_manager", 1, ::ServerDecorationManager),
        )

    val clients = mutableListOf<Client>()

    val popups = mutableListOf<XdgPopup>()
    val input = Input(this)
    val selection = Selection(this)
    val primary = PrimarySelection(this)
    val tokens = LinkedHashSet<String>()

    @Volatile
    var output = OutputInfo(1080, 1920, 2f, 70, 150)
        private set

    private val inputThread = Executors.newSingleThreadExecutor { Thread(it, "wl-input") }

    fun postInput(block: Input.() -> Unit) = inputThread.execute { synchronized(this) { input.block() } }

    fun clipboardChanged() = inputThread.execute { synchronized(this) { selection.systemChanged() } }

    fun insertText(text: String) = inputThread.execute { synchronized(this) { selection.insert(text) } }

    private val serial = AtomicInteger(1)
    private var listenFd = -1

    fun nextSerial() = serial.getAndIncrement()

    fun start() {
        listenFd = Native.listen(socketPath)
        check(listenFd >= 0) { "cannot listen on $socketPath: errno ${-listenFd}" }
        Log.i(TAG, "listening on $socketPath")
        thread(name = "wl-accept", isDaemon = true) {
            while (true) {
                val fd = Native.accept(listenFd)
                if (fd < 0) {
                    Log.w(TAG, "accept failed: errno ${-fd}")
                    SystemClock.sleep(100)
                    continue
                }
                if (synchronized(this) { clients.size } >= MAX_CLIENTS) {
                    Log.w(TAG, "refusing a client: $MAX_CLIENTS already connected")
                    Native.close(fd)
                    continue
                }
                val client = Client(this, fd)
                synchronized(this) { clients += client }
                thread(name = "wl-client-$fd", isDaemon = true) { client.run() }
            }
        }
    }

    fun outputsOf(client: Client) = client.all(OutputResource::class.java)

    @Synchronized
    fun updateOutput(info: OutputInfo) {
        if (info == output) return
        output = info
        clients.forEach { c ->
            outputsOf(c).forEach { it.sendState() }
            c.all(XdgOutput::class.java).forEach(XdgOutput::tell)
            c.all(FractionalScale::class.java).forEach(FractionalScale::tell)
        }
    }

    fun toplevelOf(surface: Surface): XdgToplevel? {
        var s: Surface? = surface
        var hops = 0
        while (s != null && hops++ < MAX_NESTING) {
            when (val role = s.role) {
                is XdgSurface -> {
                    role.toplevel?.let { return it }
                    s = role.popup?.parent?.surface
                }
                is Subsurface -> s = role.parent
                else -> return null
            }
        }
        return null
    }

    fun surfaceCommitted(surface: Surface) {
        val renderer = toplevelOf(surface)?.renderer
        when {
            renderer != null -> renderer.requestFrame()
            // A client may wait on the frame callbacks of a surface no window draws, a cursor say.
            surface.wantsFrame && toplevelOf(surface) == null -> orphans.schedule(surface)
        }
    }

    fun contentChanged(surface: Surface) {
        val cursor = synchronized(this) { surface.role as? CursorSurface }
        cursor?.onCommit()
        synchronized(this) { toplevelOf(surface)?.renderer }?.requestFrame()
    }

    @Synchronized
    fun surfaceDestroyed(surface: Surface) {
        input.surfaceDestroyed(surface)
        orphans.remove(surface)
    }

    private val orphans = OrphanFrames()

    private inner class OrphanFrames {
        private val main = Handler(Looper.getMainLooper())
        private val choreographer by lazy { Choreographer.getInstance() }
        private val waiting = LinkedHashSet<Surface>()
        private var scheduled = false

        fun schedule(surface: Surface) {
            waiting += surface
            if (scheduled) return
            scheduled = true
            main.post { choreographer.postFrameCallback(::flush) }
        }

        fun remove(surface: Surface) {
            waiting -= surface
        }

        private fun flush(nanos: Long) {
            synchronized(this@WaylandServer) {
                scheduled = false
                for (s in waiting) s.flushFrames((nanos / 1_000_000).toInt())
                waiting.clear()
            }
        }
    }
}

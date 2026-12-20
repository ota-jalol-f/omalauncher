package dev.omalauncher.ui

import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.omalauncher.wayland.Client
import dev.omalauncher.wayland.Keys
import dev.omalauncher.wayland.Surface
import dev.omalauncher.wayland.SurfaceHit
import dev.omalauncher.wayland.WaylandServer
import dev.omalauncher.wayland.WindowAsk
import dev.omalauncher.wayland.WindowManagerHooks
import dev.omalauncher.wayland.XdgToplevel
import kotlin.math.abs
import kotlin.math.roundToInt

class WindowManager : WindowManagerHooks {
    lateinit var server: WaylandServer
    private val main = Handler(Looper.getMainLooper())

    var focused by mutableStateOf<XdgToplevel?>(null)
        private set

    val appWindows = mutableStateListOf<XdgToplevel>()

    private val sizes = HashMap<XdgToplevel, Pair<Int, Int>>()

    var openAppWindow: (handle: String) -> Unit = {}

    var claim: (XdgToplevel) -> Boolean = { false }

    var release: (XdgToplevel) -> Unit = {}

    var created: (XdgToplevel) -> Unit = {}

    var focusGained: (XdgToplevel) -> Unit = {}

    var asked: (XdgToplevel, WindowAsk) -> Boolean = { _, _ -> false }

    private val embedded = HashSet<XdgToplevel>()

    /**
     * Handles tie Recents cards to windows. Cards outlive this process, so handles
     * carry a per-process session prefix: a stale card must never resolve to a
     * different window that happens to reuse its number after a restart.
     */
    private val handles = HashMap<String, XdgToplevel>()
    private val session = System.currentTimeMillis().toString(36)
    private var nextHandle = 1

    @MainThread
    fun windowByHandle(handle: String?) = handle?.let(handles::get)

    @MainThread
    fun handleOf(window: XdgToplevel) = handles.entries.firstOrNull { it.value === window }?.key

    val scale get() = server.output.factor

    override fun toplevelCreated(toplevel: XdgToplevel) {
        main.post {
            created(toplevel)
            if (claim(toplevel)) {
                embedded += toplevel
                return@post
            }
            appWindows += toplevel
            val handle = "$session-${nextHandle++}"
            handles[handle] = toplevel
            openAppWindow(handle)
        }
    }

    override fun toplevelDestroyed(toplevel: XdgToplevel) {
        main.post {
            if (embedded.remove(toplevel)) release(toplevel)
            appWindows -= toplevel
            handles.values.remove(toplevel)
            sizes -= toplevel
            if (focused === toplevel) focus(null)
        }
    }

    override fun toplevelAsked(
        toplevel: XdgToplevel,
        what: WindowAsk,
    ) {
        main.post {
            if (!asked(toplevel, what)) {
                if (what == WindowAsk.Fullscreen) toplevel.fullscreen = true
                if (what == WindowAsk.LeaveFullscreen) toplevel.fullscreen = false
                refresh(toplevel)
            }
        }
    }

    var activated: (XdgToplevel) -> Unit = {}

    var editing by mutableStateOf<XdgToplevel?>(null)
        private set

    var fieldUpdates by mutableIntStateOf(0)
        private set

    var touchedLast = false
        private set

    var touches = 0
        private set

    @MainThread
    fun touched() {
        touchedLast = true
        touches++
    }

    @MainThread
    fun moused() {
        touchedLast = false
    }

    var panelAsks by mutableIntStateOf(0)
        private set

    var panelAsker: XdgToplevel? = null
        private set

    override fun inputPanelAsked() {
        main.post {
            panelAsker = focused
            panelAsks++
        }
    }

    override fun textFieldChanged(editing: Boolean) {
        main.post {
            this.editing = if (editing) focused else null
            fieldUpdates++
        }
    }

    override fun toplevelActivated(toplevel: XdgToplevel) {
        main.post { activated(toplevel) }
    }

    @MainThread
    fun refresh(window: XdgToplevel) = synchronized(server) { configure(window) }

    @MainThread
    fun applyAppLayout(
        window: XdgToplevel,
        width: Int,
        height: Int,
    ) {
        sizes[window] = width to height
        synchronized(server) {
            window.maximized = true
            configure(window)
        }
    }

    fun close(window: XdgToplevel) = synchronized(server) { window.close() }

    @MainThread
    fun focus(toplevel: XdgToplevel?) {
        val previous = focused
        focused = toplevel
        if (editing !== toplevel) editing = null
        synchronized(server) {
            server.input.setKeyboardFocus(toplevel?.surface)
            listOfNotNull(previous, toplevel).distinct().forEach { configure(it) }
        }
        toplevel?.let(focusGained)
    }

    /** Ctrl+= and Ctrl+- are foot's font-increase and font-decrease. */
    @MainThread
    fun zoom(
        window: XdgToplevel,
        steps: Int,
    ) {
        if (window !== focused || steps == 0) return
        val code = if (steps > 0) Keys.KEY_EQUAL else Keys.KEY_MINUS
        server.postInput {
            key(Keys.KEY_LEFTCTRL, true)
            repeat(abs(steps)) {
                key(code, true)
                key(code, false)
            }
            key(Keys.KEY_LEFTCTRL, false)
        }
    }

    fun outputChanged() = sizes.keys.forEach(::configure)

    private fun configure(window: XdgToplevel) {
        val (w, h) = sizes[window] ?: return
        window.configure((w / scale).roundToInt(), (h / scale).roundToInt(), window === focused)
    }

    fun pointerMove(hit: SurfaceHit?) = server.postInput { pointerMotion(hit?.surface, hit?.x ?: 0f, hit?.y ?: 0f) }

    fun pointerButton(
        button: Int,
        pressed: Boolean,
    ) = server.postInput { pointerButton(button, pressed) }

    fun click(
        hit: SurfaceHit,
        button: Int,
    ) = server.postInput {
        pointerMotion(hit.surface, hit.x, hit.y)
        pointerButton(button, true)
        pointerButton(button, false)
    }

    fun scroll(
        dx: Float,
        dy: Float,
        source: Int,
        steps: Int = 0,
    ) = server.postInput { pointerAxis(dx, dy, source, steps) }

    fun wantsTouch(surface: Surface) = synchronized(server) { server.input.wantsTouch(surface) }

    fun touchDown(
        hit: SurfaceHit,
        id: Int,
    ) = server.postInput { touchDown(hit.surface, id, hit.x, hit.y) }

    fun touchMotion(
        id: Int,
        x: Float,
        y: Float,
    ) = server.postInput { touchMotion(id, x, y) }

    fun touchUp(id: Int) = server.postInput { touchUp(id) }

    fun onTextCursorRow(hit: SurfaceHit) =
        synchronized(server) {
            val (_, y, _, height) = server.input.textCursor(hit.surface) ?: return@synchronized false
            hit.y >= y && hit.y < y + height
        }

    fun scrollStop() = server.postInput { pointerAxisStop() }

    private var held: Surface? = null

    private val menuOpen get() = synchronized(server) { server.popups.any { it.grabbed } }

    @MainThread
    fun mousePress(
        window: XdgToplevel,
        hit: SurfaceHit?,
    ): Boolean {
        moused()
        if (!onPress(window, hit) || hit == null) return false
        if (held == null) held = hit.surface
        pointerMove(hit)
        return true
    }

    @MainThread
    fun mouseMove(
        window: XdgToplevel,
        x: Float,
        y: Float,
    ) {
        val renderer = window.renderer ?: return
        val on = held?.takeUnless { menuOpen || server.input.drag != null }
        (on?.let { renderer.hitOn(it, x, y) } ?: renderer.hitTest(x, y))?.let(::pointerMove)
    }

    fun dragOver(hit: SurfaceHit?) = pointerMove(hit)

    val dragging get() = server.input.drag != null

    val mouseLocked get() = server.input.locked

    fun relativeMove(
        dx: Float,
        dy: Float,
    ) = server.postInput { relativeMotion(dx, dy) }

    @MainThread
    fun mouseReleased() {
        held = null
    }

    @MainThread
    fun mouseTaken() {
        held = null
        pointerMove(null)
    }

    @MainThread
    fun dismissMenus(except: Client? = null) =
        synchronized(server) {
            server.popups.filter { it.grabbed && it.client !== except }.asReversed().forEach { it.dismiss() }
        }

    @MainThread
    fun onPress(
        window: XdgToplevel,
        hit: SurfaceHit?,
    ): Boolean {
        dismissMenus(except = window.client)
        if (window !== focused) focus(window)
        return hit != null
    }
}

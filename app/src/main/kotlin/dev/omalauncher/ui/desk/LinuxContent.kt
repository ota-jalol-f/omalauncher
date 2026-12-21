package dev.omalauncher.ui.desk

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import dev.omalauncher.Runtime
import dev.omalauncher.WindowSurfaceView
import dev.omalauncher.ui.CursorLook
import dev.omalauncher.wayland.AXIS_SOURCE_WHEEL
import dev.omalauncher.wayland.BTN_LEFT
import dev.omalauncher.wayland.BTN_MIDDLE
import dev.omalauncher.wayland.BTN_RIGHT
import dev.omalauncher.wayland.SurfaceHit
import dev.omalauncher.wayland.WindowAsk
import dev.omalauncher.wayland.XdgToplevel
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@SuppressLint("ClickableViewAccessibility")
class LinuxContent(
    private val context: Context,
    private val runtime: Runtime,
    private val scope: kotlinx.coroutines.CoroutineScope,
    val toplevel: XdgToplevel,
    override val icon: Drawable?,
) : DeskContent {
    private val holder =
        object : FrameLayout(context) {
            override fun onPointerCaptureChange(hasCapture: Boolean) {
                super.onPointerCaptureChange(hasCapture)
                if (!hasCapture && synchronized(wm.server) { wm.server.input.locked } && wm.focused === toplevel) wm.focus(null)
            }
        }
    override val view: View get() = holder
    override val appKey get() = "l:" + toplevel.appId
    override val title get() = runtime.displayName(toplevel.appId, toplevel.title)
    private var surface: WindowSurfaceView? = null
    private var buttons = 0
    private val wm get() = runtime.wm

    private var watch: kotlinx.coroutines.Job? = null
    private var window: DeskWindow? = null
    private var ownFullscreen = false
    private var madeFullscreen = false
    private var taken: ((MotionEvent) -> Unit)? = null
    private var last: MotionEvent? = null

    override fun attached(window: DeskWindow) {
        runtime.leavePhone(toplevel)
        this.window = window
        ownFullscreen = toplevel.fullscreen
        madeFullscreen = ownFullscreen
        holder.post { if (ownFullscreen && !window.fullscreen) window.toggleFullscreen() else shaped(window) }
        watch =
            scope.launch {
                launch {
                    snapshotFlow { toplevel in wm.appWindows }.first { !it }
                    window.close()
                }
                snapshotFlow { toplevel.title }.collect {
                    window.setTitle(title)
                    window.screen.titlesChanged()
                }
            }
        holder.setBackgroundColor(0xFF000000.toInt())
        holder.setOnTouchListener { _, e ->
            pointer(e)
            true
        }
        holder.setOnGenericMotionListener { _, e ->
            pointer(e)
            true
        }
        holder.defaultFocusHighlightEnabled = false
        holder.setOnCapturedPointerListener { _, e -> captured(e) }
        attachSurface()
    }

    private fun attachSurface() {
        surface?.let { holder.removeView(it) }
        val view = WindowSurfaceView(context, runtime, toplevel)
        holder.addView(view, 0, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        surface = view
    }

    override fun raised() = attachSurface()

    override fun resizing(active: Boolean) {
        val view = surface ?: return
        if (active && view.width > 0) view.holder.setFixedSize(view.width, view.height) else view.holder.setSizeFromLayout()
    }

    fun asked(what: WindowAsk) {
        val w = window ?: return
        when (what) {
            WindowAsk.Fullscreen -> {
                if (!ownFullscreen) madeFullscreen = !w.fullscreen
                ownFullscreen = true
                if (w.minimized) w.screen.focus(w)
                if (!w.fullscreen) w.toggleFullscreen()
            }
            WindowAsk.LeaveFullscreen -> {
                val leave = ownFullscreen && madeFullscreen && w.fullscreen
                ownFullscreen = false
                if (leave) w.toggleFullscreen()
            }
            WindowAsk.Maximize -> if (!w.maximized) w.toggleMaximize()
            WindowAsk.Unmaximize -> if (w.maximized) w.toggleMaximize()
            WindowAsk.Minimize -> w.minimize()
            WindowAsk.Move -> take { w.dragFrom(it) }
            is WindowAsk.Resize -> take { w.resizeFrom(it, what) }
            is WindowAsk.Menu -> w.screen.linuxMenu(w, (what.x * wm.scale).roundToInt(), (what.y * wm.scale).roundToInt())
        }
        shaped(w)
    }

    override fun shaped(window: DeskWindow) {
        if (!window.fullscreen) ownFullscreen = false
        toplevel.fullscreen = ownFullscreen
        toplevel.maximized = !ownFullscreen && (window.fullscreen || window.maximized)
        afterLayout { wm.refresh(toplevel) }
    }

    private fun afterLayout(then: () -> Unit) {
        val observer = holder.viewTreeObserver
        observer.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    (if (observer.isAlive) observer else holder.viewTreeObserver).removeOnPreDrawListener(this)
                    then()
                    return true
                }
            },
        )
        holder.invalidate()
    }

    private fun take(start: (MotionEvent) -> (MotionEvent) -> Unit) {
        val press = last?.takeIf { buttons != 0 } ?: return
        wm.mouseTaken()
        buttons = 0
        taken = start(press)
    }

    fun cursor(look: CursorLook) {
        holder.pointerIcon = look.icon(context)
    }

    fun locked(on: Boolean) {
        if (on && wm.focused !== toplevel) return
        holder.isFocusable = on
        holder.isFocusableInTouchMode = on
        if (on) {
            holder.requestFocus()
            holder.requestPointerCapture()
        } else {
            holder.releasePointerCapture()
            window?.screen?.takeKeyboard()
        }
    }

    private fun captured(e: MotionEvent): Boolean {
        for (i in 0 until e.historySize) wm.relativeMove(e.getHistoricalAxisValue(MotionEvent.AXIS_X, i) / wm.scale, e.getHistoricalAxisValue(MotionEvent.AXIS_Y, i) / wm.scale)
        wm.relativeMove(e.x / wm.scale, e.y / wm.scale)
        when (e.actionMasked) {
            MotionEvent.ACTION_BUTTON_PRESS -> BUTTONS.firstOrNull { it.first == e.actionButton }?.let { wm.pointerButton(it.second, true) }
            MotionEvent.ACTION_BUTTON_RELEASE -> BUTTONS.firstOrNull { it.first == e.actionButton }?.let { wm.pointerButton(it.second, false) }
            MotionEvent.ACTION_SCROLL -> scrolled(e)
        }
        return true
    }

    private fun scrolled(e: MotionEvent) {
        val v = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        val h = e.getAxisValue(MotionEvent.AXIS_HSCROLL)
        wm.scroll(-h * WHEEL_STEP, -v * WHEEL_STEP, AXIS_SOURCE_WHEEL, (-v).roundToInt())
    }

    private fun dragOver(e: MotionEvent) {
        val over = window?.screen?.linuxAt(e.rawX, e.rawY)
        wm.dragOver(over?.hitFromScreen(e.rawX, e.rawY))
    }

    private fun hitFromScreen(
        x: Float,
        y: Float,
    ): SurfaceHit? {
        val at = IntArray(2)
        holder.getLocationInWindow(at)
        return toplevel.renderer?.hitTest(x - at[0], y - at[1])
    }

    private fun hit(e: MotionEvent) = toplevel.renderer?.hitTest(e.x, e.y)

    private fun pointer(e: MotionEvent) {
        taken?.let { mover ->
            mover(e)
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) taken = null
            return
        }
        last?.recycle()
        last = MotionEvent.obtain(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val state = if (e.buttonState == 0) MotionEvent.BUTTON_PRIMARY else e.buttonState
                if (!wm.mousePress(toplevel, hit(e))) return
                for ((bit, code) in BUTTONS) if (state and bit != 0) wm.pointerButton(code, true)
                buttons = state
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_ENTER -> if (wm.dragging) dragOver(e) else wm.mouseMove(toplevel, e.x, e.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                for ((bit, code) in BUTTONS) if (buttons and bit != 0) wm.pointerButton(code, false)
                wm.mouseReleased()
                buttons = 0
            }
            MotionEvent.ACTION_HOVER_EXIT -> wm.pointerMove(null)
            MotionEvent.ACTION_SCROLL -> {
                hit(e)?.let { wm.pointerMove(it) }
                scrolled(e)
            }
        }
    }

    override fun focusChanged(focused: Boolean) {
        if (focused) {
            runtime.keyboard.target = null
            wm.focus(toplevel)
        } else {
            wm.dismissMenus()
            if (wm.focused === toplevel) wm.focus(null)
        }
    }

    override fun key(event: KeyEvent): Boolean {
        if (wm.focused !== toplevel) wm.focus(toplevel)
        runtime.keyboard.target = null
        return runtime.keyboard.handle(event)
    }

    override fun text(value: CharSequence): Boolean {
        if (wm.focused !== toplevel) wm.focus(toplevel)
        val keyboard = runtime.keyboard
        val was = keyboard.target
        keyboard.target = null
        keyboard.type(value)
        keyboard.target = was
        return true
    }

    override fun snapshot(done: (Bitmap?) -> Unit) = surface?.picture()?.let(done) ?: copy(surface, done)

    override fun park(): (DeskScreen) -> DeskContent? {
        watch?.cancel()
        if (wm.focused === toplevel) wm.focus(null)
        return { s -> if (toplevel in wm.appWindows) LinuxContent(s.ui, runtime, scope, toplevel, icon) else null }
    }

    override fun closed() {
        watch?.cancel()
        if (toplevel in wm.appWindows) wm.close(toplevel)
    }

    companion object {
        const val WHEEL_STEP = 15f
        private val BUTTONS = listOf(MotionEvent.BUTTON_PRIMARY to BTN_LEFT, MotionEvent.BUTTON_SECONDARY to BTN_RIGHT, MotionEvent.BUTTON_TERTIARY to BTN_MIDDLE)

        fun copy(
            view: android.view.SurfaceView?,
            done: (Bitmap?) -> Unit,
        ) {
            if (view == null || view.width < 2 || view.height < 2 || !view.holder.surface.isValid) return done(null)
            val scale = minOf(1f, AndroidContent.SNAPSHOT_WIDTH / view.width)
            val bitmap = Bitmap.createBitmap((view.width * scale).toInt().coerceAtLeast(1), (view.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            bitmap.setHasMipMap(true)
            runCatching { PixelCopy.request(view, bitmap, { done(if (it == PixelCopy.SUCCESS) bitmap else null) }, Handler(Looper.getMainLooper())) }
                .onFailure { done(null) }
        }
    }
}

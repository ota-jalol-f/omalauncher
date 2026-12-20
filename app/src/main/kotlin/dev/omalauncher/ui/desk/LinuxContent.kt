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
import android.widget.FrameLayout
import dev.omalauncher.Runtime
import dev.omalauncher.WindowSurfaceView
import dev.omalauncher.wayland.AXIS_SOURCE_WHEEL
import dev.omalauncher.wayland.BTN_LEFT
import dev.omalauncher.wayland.BTN_MIDDLE
import dev.omalauncher.wayland.BTN_RIGHT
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
    private val holder = FrameLayout(context)
    override val view: View get() = holder
    override val appKey get() = "l:" + toplevel.appId
    override val title get() = runtime.displayName(toplevel.appId, toplevel.title)
    private var surface: WindowSurfaceView? = null
    private var buttons = 0
    private val wm get() = runtime.wm

    private var watch: kotlinx.coroutines.Job? = null

    override fun attached(window: DeskWindow) {
        runtime.leavePhone(toplevel)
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

    private fun hit(e: MotionEvent) = toplevel.renderer?.hitTest(e.x, e.y)

    private fun pointer(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hit = hit(e)
                val state = if (e.buttonState == 0) MotionEvent.BUTTON_PRIMARY else e.buttonState
                if (!wm.onPress(toplevel, hit) || hit == null) return
                wm.pointerMove(hit)
                for ((bit, code) in BUTTONS) if (state and bit != 0) wm.pointerButton(code, true)
                buttons = state
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_HOVER_MOVE, MotionEvent.ACTION_HOVER_ENTER -> hit(e)?.let { wm.pointerMove(it) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                for ((bit, code) in BUTTONS) if (buttons and bit != 0) wm.pointerButton(code, false)
                buttons = 0
            }
            MotionEvent.ACTION_HOVER_EXIT -> wm.pointerMove(null)
            MotionEvent.ACTION_SCROLL -> {
                hit(e)?.let { wm.pointerMove(it) }
                val v = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
                val h = e.getAxisValue(MotionEvent.AXIS_HSCROLL)
                wm.scroll(-h * WHEEL_STEP, -v * WHEEL_STEP, AXIS_SOURCE_WHEEL, (-v).roundToInt())
            }
        }
    }

    override fun focusChanged(focused: Boolean) {
        if (focused) {
            runtime.keyboard.target = null
            wm.focus(toplevel)
        }
    }

    override fun key(event: KeyEvent): Boolean {
        if (wm.focused !== toplevel) wm.focus(toplevel)
        runtime.keyboard.target = null
        return runtime.keyboard.handle(event)
    }

    override fun text(value: CharSequence): Boolean {
        if (wm.focused !== toplevel) wm.focus(toplevel)
        runtime.keyboard.target = null
        runtime.keyboard.type(value)
        return true
    }

    override fun snapshot(done: (Bitmap?) -> Unit) = surface?.picture()?.let(done) ?: copy(surface, done)

    override fun park(): (DeskScreen) -> DeskContent? {
        watch?.cancel()
        if (wm.focused === toplevel) wm.focus(null)
        return { s -> if (toplevel in wm.appWindows) LinuxContent(s.context, runtime, scope, toplevel, icon) else null }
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

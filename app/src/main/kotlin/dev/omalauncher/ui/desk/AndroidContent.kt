package dev.omalauncher.ui.desk

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import dev.omalauncher.R
import dev.omalauncher.desk.shell.ShellLink

@SuppressLint("ClickableViewAccessibility")
class AndroidContent(
    context: android.content.Context,
    private val shell: ShellLink,
    override val appKey: String,
    private val launchArgs: List<String>,
    override val icon: Drawable?,
    private val label: String,
    override val portrait: Boolean,
    private val density: Int,
    private val percent: Int,
    private val kept: Int = NONE,
) : DeskContent,
    SurfaceHolder.Callback {
    private lateinit var window: DeskWindow
    private val holder = FrameLayout(context)
    override val view: View get() = holder
    override val title get() = taskLabel.ifEmpty { label }
    override val scalable get() = true
    override val typesByItself get() = display >= 0
    private var surface: SurfaceView? = null
    private var display = kept
    private var width = 0
    private var height = 0
    private var closed = false
    private var parked = false
    private var seenTask = false
    private var launched = false
    private var emptyPolls = 0
    private var taskLabel = ""
    private var buttons = 0
    private var hovering = false
    private var dpi = density * percent / 100

    override fun attached(window: DeskWindow) {
        this.window = window
        holder.setBackgroundColor(0xFF000000.toInt())
        attachSurface()
    }

    private fun failed(reason: String) {
        val text = if (reason == NO_SHELL) window.context.getString(R.string.desk_need_shell) else window.context.getString(R.string.desk_open_failed, label)
        window.screen.showNotice(text)
        window.close()
    }

    override fun park(): (DeskScreen) -> DeskContent? {
        parked = true
        if (display >= 0) shell.surface(display, null)
        val id = display
        return { s -> AndroidContent(s.ui, shell, appKey, launchArgs, icon, label, portrait, s.context.resources.displayMetrics.densityDpi, percent, id) }
    }

    private fun attachSurface() {
        surface?.let { holder.removeView(it) }
        val view = SurfaceView(window.context)
        view.holder.addCallback(this)
        view.setOnTouchListener { _, e ->
            forward(e)
            true
        }
        view.setOnGenericMotionListener { _, e ->
            forward(e)
            true
        }
        view.setOnHoverListener { _, e ->
            forward(e)
            true
        }
        holder.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        surface = view
    }

    override fun raised() = attachSurface()

    override fun resizing(active: Boolean) {
        val holder = surface?.holder ?: return
        if (active && width > 0) holder.setFixedSize(width, height) else holder.setSizeFromLayout()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (display >= 0 && !closed) shell.surface(display, holder.surface)
    }

    override fun surfaceChanged(
        holder: SurfaceHolder,
        format: Int,
        width: Int,
        height: Int,
    ) {
        if (closed || width < 2 || height < 2) return
        if (display < 0) return start(holder, width, height)
        if (width == this.width && height == this.height) return
        if (this.width == 0) comeBack(holder)
        this.width = width
        this.height = height
        shell.resize(display, width, height, dpi)
    }

    private fun start(
        holder: SurfaceHolder,
        width: Int,
        height: Int,
    ) {
        if (!shell.up) return failed(NO_SHELL)
        display = shell.create(holder.surface, width, height, dpi)
        this.width = width
        this.height = height
        if (display < 0) return failed("")
        window.screen.host.activity?.shareFocus()
        val id = display
        worker.post {
            val out = shell.launch(id, launchArgs)
            if (out.contains("Error") || out.contains("Exception")) {
                window.post { failed(out.lineSequence().lastOrNull { it.isNotBlank() }.orEmpty()) }
            } else {
                launched = true
            }
        }
        watchTasks()
    }

    private fun comeBack(holder: SurfaceHolder) {
        val id = display
        worker.post {
            val stayed = (shell.tasks(id)?.count ?: 0) > 0
            window.post {
                if (closed || parked || display != id) return@post
                if (stayed) {
                    launched = true
                    watchTasks()
                } else {
                    shell.release(id)
                    display = NONE
                    start(holder, width, height)
                }
            }
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        if (display >= 0 && !closed && !parked) shell.surface(display, null)
    }

    private fun watchTasks() {
        val id = display
        worker.postDelayed(
            object : Runnable {
                override fun run() {
                    if (closed || parked || display != id) return
                    val tasks = shell.tasks(id)
                    if (tasks != null) {
                        if (tasks.count > 0) seenTask = true
                        emptyPolls = if (launched && tasks.count == 0) emptyPolls + 1 else 0
                        val gone = emptyPolls > 0 && (seenTask || emptyPolls >= EMPTY_POLLS)
                        window.post {
                            if (closed) return@post
                            if (gone) {
                                window.close()
                            } else if (tasks.label.isNotEmpty() && tasks.label != taskLabel) {
                                taskLabel = tasks.label
                                window.setTitle(title)
                                window.screen.titlesChanged()
                            }
                        }
                    }
                    worker.postDelayed(this, TASK_POLL_MS)
                }
            },
            TASK_POLL_MS,
        )
    }

    private fun forward(e: MotionEvent) {
        if (display < 0) return
        val mouse = e.isFromSource(InputDevice.SOURCE_MOUSE) || e.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE
        val n = e.pointerCount
        val props = Array(n) { MotionEvent.PointerProperties().also { p -> e.getPointerProperties(it, p) } }
        val coords =
            Array(n) {
                MotionEvent.PointerCoords().also { c ->
                    e.getPointerCoords(it, c)
                    c.x = e.getX(it)
                    c.y = e.getY(it)
                }
            }
        val source = if (mouse) InputDevice.SOURCE_MOUSE else InputDevice.SOURCE_TOUCHSCREEN
        if (mouse) props.forEach { it.toolType = MotionEvent.TOOL_TYPE_MOUSE }
        fun send(
            action: Int,
            buttonState: Int,
            actionButton: Int = 0,
        ) {
            val m = MotionEvent.obtain(e.downTime, e.eventTime, action, n, props, coords, e.metaState, buttonState, 1f, 1f, 0, 0, source, 0)
            if (actionButton != 0) runCatching { MotionEvent::class.java.getMethod("setActionButton", Int::class.javaPrimitiveType).invoke(m, actionButton) }
            shell.event(display, m)
            m.recycle()
        }
        if (!mouse) {
            send(e.action, 0)
            return
        }
        val state = e.buttonState
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (hovering) {
                    send(MotionEvent.ACTION_HOVER_EXIT, 0)
                    hovering = false
                }
                send(MotionEvent.ACTION_DOWN, state)
                val pressed = state and buttons.inv()
                if (pressed != 0) send(MotionEvent.ACTION_BUTTON_PRESS, state, Integer.lowestOneBit(pressed))
                buttons = state
            }
            MotionEvent.ACTION_MOVE -> send(MotionEvent.ACTION_MOVE, buttons)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val released = buttons
                if (released != 0) send(MotionEvent.ACTION_BUTTON_RELEASE, 0, Integer.lowestOneBit(released))
                send(MotionEvent.ACTION_UP, 0)
                buttons = 0
            }
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                if (!hovering) {
                    send(MotionEvent.ACTION_HOVER_ENTER, 0)
                    hovering = true
                }
                send(MotionEvent.ACTION_HOVER_MOVE, 0)
            }
            MotionEvent.ACTION_HOVER_EXIT -> {
                if (hovering) send(MotionEvent.ACTION_HOVER_EXIT, 0)
                hovering = false
            }
            MotionEvent.ACTION_SCROLL -> send(MotionEvent.ACTION_SCROLL, 0)
            else -> Unit
        }
    }

    override fun takeFocus() {
        if (display >= 0) shell.focusDisplay(display)
    }

    override fun pressField() {
        takeFocus()
        tap(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    override fun key(event: KeyEvent): Boolean {
        if (display < 0) return false
        shell.event(display, KeyEvent(event))
        return true
    }

    override fun text(value: CharSequence): Boolean {
        if (display < 0) return false
        val map = android.view.KeyCharacterMap.load(android.view.KeyCharacterMap.VIRTUAL_KEYBOARD)
        for (ch in value) {
            if (ch == '\n') {
                tap(KeyEvent.KEYCODE_ENTER)
                continue
            }
            map.getEvents(charArrayOf(ch))?.forEach { shell.event(display, it) }
        }
        return true
    }

    fun tap(code: Int) {
        if (display < 0) return
        val now = SystemClock.uptimeMillis()
        shell.event(display, KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
        shell.event(display, KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
    }

    override fun back(): Boolean {
        tap(KeyEvent.KEYCODE_BACK)
        return true
    }

    override fun setScale(percent: Int) {
        dpi = density * percent / 100
        if (display >= 0 && width > 0) shell.resize(display, width, height, dpi)
    }

    override fun snapshot(done: (Bitmap?) -> Unit) {
        val view = surface
        if (view == null || view.width < 2 || view.height < 2 || !view.holder.surface.isValid) return done(null)
        val scale = minOf(1f, SNAPSHOT_WIDTH / view.width.toFloat())
        val bitmap = Bitmap.createBitmap((view.width * scale).toInt().coerceAtLeast(1), (view.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        bitmap.setHasMipMap(true)
        runCatching {
            PixelCopy.request(view, bitmap, { result -> done(if (result == PixelCopy.SUCCESS) bitmap else null) }, Handler(android.os.Looper.getMainLooper()))
        }.onFailure { done(null) }
    }

    override fun closed() {
        closed = true
        if (display >= 0) shell.release(display)
        display = -1
    }

    companion object {
        const val NONE = -1
        private const val NO_SHELL = "shell"
        const val TASK_POLL_MS = 1500L
        private const val EMPTY_POLLS = 2
        const val SNAPSHOT_WIDTH = 1280f
        private val worker by lazy { Handler(HandlerThread("desk-android").apply { start() }.looper) }
    }
}

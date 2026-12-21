package dev.omalauncher.ui.desk

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.omalauncher.ui.desk.chrome.DeskStyle
import dev.omalauncher.ui.desk.chrome.Glyph
import dev.omalauncher.ui.desk.chrome.SharedIcon
import dev.omalauncher.ui.desk.chrome.WindowShadow
import dev.omalauncher.wayland.WindowAsk

@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class DeskWindow(
    val screen: DeskScreen,
    content: DeskContent,
) : FrameLayout(screen.ui) {
    var content = content
        private set
    val number = ids.incrementAndGet()
    private val style: DeskStyle = screen.style
    private val shadow = WindowShadow(style)
    val frame = LinearLayout(context)
    val bar = LinearLayout(context)
    lateinit var title: TextView
        private set
    private val body = FrameLayout(context)
    var minimized = false
        private set
    var fullscreen = false
        private set
    val maximized get() = restore != null && placed == screen.workArea().withBorder()
    private var placed = Rect()
    var restore: Rect? = null
    private var beforeFullscreen: Rect? = null
    var snapshot: Bitmap? = null
    var scalePercent = 100
    val border get() = style.dp(6)
    private val barHeight get() = barHeight(style)

    init {
        clipChildren = false
        setWillNotDraw(false)
        addView(frame, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        bar.setOnTouchListener(TitleDrag())
        build()
        content.attached(this)
    }

    fun restyle() {
        val fresh = content.restyled()
        val replaced = fresh !== content
        if (replaced) {
            content.closed()
            content = fresh
        }
        build()
        if (replaced) fresh.attached(this) else fresh.raised()
        focused(screen.top() === this)
    }

    private fun outline() {
        frame.background = style.round(style.chrome, RADIUS)
        frame.foreground = style.round(0, RADIUS, style.edge)
    }

    override fun onDraw(canvas: Canvas) {
        if (fullscreen) return
        shadow.draw(canvas, frame.left.toFloat(), frame.top.toFloat(), frame.right.toFloat(), frame.bottom.toFloat(), style.dp(RADIUS).toFloat())
    }

    private fun build() {
        frame.removeAllViews()
        bar.removeAllViews()
        body.removeAllViews()
        if (!fullscreen) setPadding(border, border, border, border)
        frame.orientation = LinearLayout.VERTICAL
        if (!fullscreen) outline()
        frame.clipToOutline = true
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(style.dp(12), 0, style.dp(10), 0)
        bar.addView(lights(screen, { close() }, { minimize() }, { toggleFullscreen() }))
        val icon = ImageView(context).apply { setImageDrawable(content.icon?.let(::SharedIcon)) }
        bar.addView(icon, LinearLayout.LayoutParams(style.dp(15), style.dp(15)).apply { leftMargin = style.dp(6) })
        title = style.text(content.title, 12.5f, style.textDim, bold = true)
        title.setPadding(style.dp(8), 0, style.dp(8), 0)
        bar.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        if (content.scalable) {
            val menu = ImageView(context).apply {
                setImageDrawable(Glyph(Glyph.Kind.DOTS, style.textDim))
                style.hoverable(this, 6f)
                setOnClickListener { screen.windowMenu(this@DeskWindow, it) }
            }
            bar.addView(menu, LinearLayout.LayoutParams(style.dp(26), style.dp(20)))
        }
        frame.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, barHeight))
        body.setBackgroundColor(style.panelSolid)
        frame.addView(body, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        body.addView(content.view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun focused(on: Boolean) {
        shadow.strength(on)
        invalidate()
        bar.setBackgroundColor(if (on) style.chromeFocused else style.chrome)
        title.setTextColor(if (on) style.text else style.textDim)
        if (on) screen.takeKeyboard()
        content.focusChanged(on)
    }

    fun setTitle(value: String) {
        if (title.text != value) title.text = value
    }

    fun bounds() = Rect(x.toInt(), y.toInt(), x.toInt() + width, y.toInt() + height)

    fun place(r: Rect) {
        placed = Rect(r)
        x = r.left.toFloat()
        y = r.top.toFloat()
        val lp = layoutParams as LayoutParams
        if (lp.width != r.width() || lp.height != r.height()) {
            lp.width = r.width()
            lp.height = r.height()
            layoutParams = lp
        }
    }

    fun placedBounds() = if (placed.isEmpty) visibleBounds() else Rect(placed.left + border, placed.top + border, placed.right - border, placed.bottom - border)

    fun visibleBounds() = Rect(x.toInt() + border, y.toInt() + border, x.toInt() + width - border, y.toInt() + height - border)

    fun contentRect(): Rect {
        val at = IntArray(2)
        body.getLocationInWindow(at)
        return Rect(at[0], at[1], at[0] + body.width, at[1] + body.height)
    }

    fun screenResized(
        from: Rect,
        to: Rect,
    ) {
        fun refit(r: Rect) = DeskLayout.moved(Rect(r.left + border, r.top + border, r.right - border, r.bottom - border), from, to).withBorder()
        restore = restore?.let(::refit)
        beforeFullscreen = beforeFullscreen?.let(::refit)
        if (fullscreen) place(Rect(0, 0, screen.root.width, screen.root.height)) else place(refit(Rect(x.toInt(), y.toInt(), x.toInt() + layoutParams.width, y.toInt() + layoutParams.height)))
    }

    fun raise() {
        bringToFront()
        content.raised()
    }

    fun park(): ParkedWindow? {
        val again = content.park()
        if (again == null) content.closed()
        return again?.let { ParkedWindow(beforeFullscreen ?: bounds(), restore, minimized, fullscreen, scalePercent, it) }
    }

    fun settle(
        was: ParkedWindow,
        from: Rect,
        to: Rect,
    ) {
        scalePercent = was.scalePercent
        place(was.bounds)
        restore = was.restore
        if (from != to) screenResized(from, to)
        if (was.fullscreen) toggleFullscreen()
        if (was.minimized) minimize()
    }

    fun close() {
        content.closed()
        screen.removeWindow(this)
    }

    fun minimize() {
        if (minimized) return
        if (fullscreen) toggleFullscreen()
        grabSnapshot()
        minimized = true
        visibility = GONE
        content.hidden(true)
        screen.windowMinimized(this)
    }

    fun restoreFromDock() {
        if (!minimized) return
        minimized = false
        visibility = VISIBLE
        content.hidden(false)
    }

    fun grabSnapshot(done: () -> Unit = {}) {
        content.snapshot { bitmap ->
            if (bitmap != null) snapshot = bitmap
            done()
        }
    }

    fun toggleMaximize() {
        val saved = restore
        if (saved != null && !fullscreen) {
            restore = null
            place(saved)
        } else if (!fullscreen) {
            restore = bounds()
            place(screen.workArea().withBorder())
        }
        content.shaped(this)
    }

    fun snapTo(area: Rect) {
        if (fullscreen) toggleFullscreen()
        if (restore == null) restore = bounds()
        place(area.withBorder())
        content.shaped(this)
    }

    private fun Rect.withBorder() = Rect(left - border, top - border, right + border, bottom + border)

    fun toggleFullscreen() {
        if (!fullscreen) {
            screen.focus(this)
            beforeFullscreen = bounds()
            fullscreen = true
            bar.visibility = GONE
            frame.background = null
            frame.foreground = null
            setPadding(0, 0, 0, 0)
            place(Rect(0, 0, screen.root.width, screen.root.height))
            screen.enterFullscreen(this)
        } else {
            fullscreen = false
            bar.visibility = VISIBLE
            outline()
            setPadding(border, border, border, border)
            beforeFullscreen?.let(::place)
            beforeFullscreen = null
            screen.exitFullscreen(this)
        }
        content.shaped(this)
    }

    fun edgeAt(
        x: Float,
        y: Float,
    ): Int {
        if (fullscreen || minimized) return 0
        val lx = x - this.x
        val ly = y - this.y
        if (lx < 0 || ly < 0 || lx > width || ly > height) return 0
        val grab = border * 2f
        var edge = 0
        if (lx < grab) edge = edge or LEFT
        if (lx > width - grab) edge = edge or RIGHT
        if (ly < grab) edge = edge or TOP
        if (ly > height - grab) edge = edge or BOTTOM
        val inside = lx > border && ly > border && lx < width - border && ly < height - border
        if (inside && edge != 0) {
            val corner = border * 3f
            val nearCorner = (lx < corner || lx > width - corner) && (ly < corner || ly > height - corner)
            if (!nearCorner) return 0
        }
        return edge
    }

    fun dragFrom(press: MotionEvent): (MotionEvent) -> Unit {
        if (fullscreen) toggleFullscreen()
        val drag = TitleDrag()
        val down = MotionEvent.obtain(press).apply { action = MotionEvent.ACTION_DOWN }
        drag.onTouch(bar, down)
        down.recycle()
        return { drag.onTouch(bar, it) }
    }

    fun resizeFrom(
        press: MotionEvent,
        edges: WindowAsk.Resize,
    ): (MotionEvent) -> Unit {
        if (fullscreen) return {}
        resizeEdge = (if (edges.left) LEFT else 0) or (if (edges.top) TOP else 0) or (if (edges.right) RIGHT else 0) or (if (edges.bottom) BOTTOM else 0)
        startRaw = floatArrayOf(press.rawX, press.rawY)
        startBounds = bounds()
        return { onTouchEvent(it) }
    }

    private var resizeEdge = 0
    private var resizing = false
    private var startRaw = floatArrayOf(0f, 0f)
    private var startBounds = Rect()

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            screen.focus(this)
            resizeEdge = edgeAt(x + e.x, y + e.y)
            if (resizeEdge != 0) {
                startRaw = floatArrayOf(e.rawX, e.rawY)
                startBounds = bounds()
                return true
            }
        }
        return false
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (resizeEdge == 0) return e.actionMasked == MotionEvent.ACTION_DOWN && edgeAt(x + e.x, y + e.y) != 0
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dx = (e.rawX - startRaw[0]).toInt()
                val dy = (e.rawY - startRaw[1]).toInt()
                restore = null
                if (!resizing) {
                    resizing = true
                    content.resizing(true)
                }
                place(DeskLayout.resize(startBounds, resizeEdge, dx, dy, style.dp(360), style.dp(240), screen.workArea()))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                resizeEdge = 0
                if (resizing) {
                    resizing = false
                    content.resizing(false)
                    content.shaped(this)
                }
            }
        }
        return true
    }

    private inner class TitleDrag : OnTouchListener {
        private var x0 = 0f
        private var y0 = 0f
        private var start = Rect()
        private var lastTap = 0L
        private var moved = false

        override fun onTouch(
            v: View,
            e: MotionEvent,
        ): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    screen.focus(this@DeskWindow)
                    x0 = e.rawX
                    y0 = e.rawY
                    start = bounds()
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - x0
                    val dy = e.rawY - y0
                    if (!moved && Math.abs(dx) + Math.abs(dy) < style.dp(3)) return true
                    if (!moved) {
                        moved = true
                        val saved = restore
                        if (saved != null) {
                            restore = null
                            val w = saved.width()
                            val left = (e.rawX - w * ((x0 - start.left) / start.width().coerceAtLeast(1))).toInt()
                            start = Rect(left, start.top, left + w, start.top + saved.height())
                            place(start)
                        }
                    }
                    val top = maxOf(screen.workArea().top - border, (start.top + dy).toInt())
                    place(Rect((start.left + dx).toInt(), top, (start.left + dx).toInt() + start.width(), top + start.height()))
                    screen.snapPreview(DeskLayout.snapZone(e.rawX, e.rawY, screen.root.width, screen.workArea(), style.dp(4)))
                }
                MotionEvent.ACTION_UP -> {
                    val zone = DeskLayout.snapZone(e.rawX, e.rawY, screen.root.width, screen.workArea(), style.dp(4))
                    screen.snapPreview(null)
                    if (moved && zone != null) {
                        restore = start
                        place(Rect(zone.left - border, zone.top - border, zone.right + border, zone.bottom + border))
                    }
                    if (moved) content.shaped(this@DeskWindow)
                    if (!moved) {
                        if (e.eventTime - lastTap < DOUBLE_CLICK_MS) toggleMaximize()
                        lastTap = e.eventTime
                    }
                }
                MotionEvent.ACTION_CANCEL -> screen.snapPreview(null)
            }
            return true
        }
    }

    companion object {
        private val ids = java.util.concurrent.atomic.AtomicInteger()

        fun lights(
            screen: DeskScreen,
            close: () -> Unit,
            minimize: () -> Unit,
            expand: () -> Unit,
            full: Boolean = false,
        ): LinearLayout {
            val style = screen.style
            val group = LinearLayout(screen.ui)
            group.gravity = Gravity.CENTER_VERTICAL
            val all =
                listOf(Triple(style.red, Glyph.Kind.CLOSE, close), Triple(style.yellow, Glyph.Kind.MINUS, minimize), Triple(style.green, if (full) Glyph.Kind.SHRINK else Glyph.Kind.EXPAND, expand)).map { (color, glyph, action) ->
                    ImageView(screen.ui).apply {
                        background = style.round(color, 7f)
                        setImageDrawable(Glyph(glyph, 0xB0000000.toInt(), 2.6f))
                        imageAlpha = 0
                        setOnClickListener { action() }
                    }
                }
            for (light in all) {
                group.addView(light, LinearLayout.LayoutParams(style.dp(12), style.dp(12)).apply { rightMargin = style.dp(8) })
                light.setOnHoverListener { _, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_HOVER_ENTER -> all.forEach { it.imageAlpha = 255 }
                        MotionEvent.ACTION_HOVER_EXIT -> all.forEach { it.imageAlpha = 0 }
                    }
                    false
                }
            }
            return group
        }

        const val RADIUS = 11f

        fun barHeight(style: DeskStyle) = style.dp(28)

        const val LEFT = 1
        const val TOP = 2
        const val RIGHT = 4
        const val BOTTOM = 8
        const val DOUBLE_CLICK_MS = 400L
    }
}

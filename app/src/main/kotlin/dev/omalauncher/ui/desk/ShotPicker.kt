package dev.omalauncher.ui.desk

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import dev.omalauncher.R
import dev.omalauncher.ui.desk.chrome.DeskStyle
import dev.omalauncher.ui.desk.chrome.Glyph

@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class ShotPicker(
    private val screen: DeskScreen,
    mode: Mode,
) : FrameLayout(screen.context) {
    enum class Mode { WINDOW, AREA }

    private val style: DeskStyle = screen.style
    private val tools = LinearLayout(context)
    private var mode = mode
    private var hovered: DeskWindow? = null
    private var from: FloatArray? = null
    private val area = Rect()
    private val dim = Paint().apply { color = 0x66000000 }
    private val tint = Paint().apply { color = (screen.style.accent and 0x00FFFFFF) or 0x66000000 }
    private val line =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            this.style = Paint.Style.STROKE
            strokeWidth = this@ShotPicker.style.density
        }
    private val size =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            textSize = this@ShotPicker.style.density * 12
            setShadowLayer(this@ShotPicker.style.density * 3, 0f, 0f, 0xFF000000.toInt())
        }

    init {
        elevation = style.dp(80).toFloat()
        setWillNotDraw(false)
        isClickable = true
        tools.gravity = Gravity.CENTER_VERTICAL
        tools.background = style.round(style.panelSolid, 14f)
        tools.setPadding(style.dp(6), style.dp(6), style.dp(6), style.dp(6))
        tools.isClickable = true
        buildTools()
        addView(tools, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = style.dp(48) })
        setOnTouchListener { _, e ->
            touched(e)
            true
        }
        setOnHoverListener { _, e ->
            hover(e.x, e.y)
            true
        }
    }

    fun swap() = choose(if (mode == Mode.AREA) Mode.WINDOW else Mode.AREA)

    private fun choose(next: Mode) {
        mode = next
        from = null
        area.setEmpty()
        hovered = null
        buildTools()
        invalidate()
    }

    private fun buildTools() {
        tools.removeAllViews()
        tools.addView(tool(Glyph.Kind.SCREEN_WHOLE, R.string.desk_shot_screen, false) { screen.shootScreen() })
        tools.addView(tool(Glyph.Kind.WINDOWS, R.string.desk_shot_window, mode == Mode.WINDOW) { choose(Mode.WINDOW) })
        tools.addView(tool(Glyph.Kind.SELECTION, R.string.desk_shot_area, mode == Mode.AREA) { choose(Mode.AREA) })
        tools.addView(tool(Glyph.Kind.CLOSE, R.string.desk_cancel, false) { screen.closeShotPicker() })
    }

    private fun tool(
        glyph: Glyph.Kind,
        label: Int,
        on: Boolean,
        click: () -> Unit,
    ): View {
        val v = LinearLayout(context)
        v.gravity = Gravity.CENTER_VERTICAL
        v.setPadding(style.dp(12), 0, style.dp(12), 0)
        v.addView(ImageView(context).apply { setImageDrawable(Glyph(glyph, style.text)) }, LinearLayout.LayoutParams(style.dp(18), style.dp(18)))
        v.addView(style.text(context.getString(label), 13f, style.text), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = style.dp(8) })
        style.hoverable(v, 9f, if (on) style.selected else 0)
        v.setOnClickListener { click() }
        v.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, style.dp(36))
        return v
    }

    private fun windowAt(
        x: Float,
        y: Float,
    ) = screen.windows.lastOrNull { !it.minimized && it.visibleBounds().contains(x.toInt(), y.toInt()) }

    private fun hover(
        x: Float,
        y: Float,
    ) {
        if (mode != Mode.WINDOW) return
        val next = windowAt(x, y)
        if (next === hovered) return
        hovered = next
        invalidate()
    }

    private fun touched(e: MotionEvent) {
        if (mode == Mode.WINDOW) {
            hover(e.x, e.y)
            if (e.actionMasked == MotionEvent.ACTION_UP) windowAt(e.x, e.y)?.let(screen::shootWindow)
            return
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> from = floatArrayOf(e.x, e.y)
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                val start = from ?: return
                area.set(minOf(start[0], e.x).toInt(), minOf(start[1], e.y).toInt(), maxOf(start[0], e.x).toInt(), maxOf(start[1], e.y).toInt())
                invalidate()
            }
        }
        tools.visibility = if (e.actionMasked == MotionEvent.ACTION_UP) View.VISIBLE else View.INVISIBLE
        if (e.actionMasked != MotionEvent.ACTION_UP) return
        from = null
        if (area.width() >= SMALLEST && area.height() >= SMALLEST) screen.shootArea(Rect(area)) else area.setEmpty()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (mode == Mode.WINDOW) {
            hovered?.visibleBounds()?.let { canvas.drawRoundRect(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat(), style.dp(11).toFloat(), style.dp(11).toFloat(), tint) }
            return
        }
        val w = width.toFloat()
        val h = height.toFloat()
        if (area.isEmpty) return canvas.drawRect(0f, 0f, w, h, dim)
        val l = area.left.toFloat()
        val t = area.top.toFloat()
        val r = area.right.toFloat()
        val b = area.bottom.toFloat()
        canvas.drawRect(0f, 0f, w, t, dim)
        canvas.drawRect(0f, b, w, h, dim)
        canvas.drawRect(0f, t, l, b, dim)
        canvas.drawRect(r, t, w, b, dim)
        canvas.drawRect(l, t, r, b, line)
        canvas.drawText("${area.width()} × ${area.height()}", l + style.dp(4), if (b + style.dp(18) < h) b + style.dp(16) else b - style.dp(8), size)
    }

    private companion object {
        const val SMALLEST = 6
    }
}

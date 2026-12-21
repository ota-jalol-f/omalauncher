package dev.omalauncher.ui.desk.chrome

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import dev.omalauncher.ui.CursorLook
import dev.omalauncher.wayland.CursorShape

class PointerView(
    context: Context,
    private val style: DeskStyle,
) : View(context) {
    enum class Shape { ARROW, HORIZONTAL, VERTICAL, DIAGONAL, ANTI_DIAGONAL, MOVE, TEXT, HAND, CROSS, WAIT, FORBIDDEN }

    private var picture: Bitmap? = null
    private var hotX = 0f
    private var hotY = 0f
    private var hidden = false

    var carried: Bitmap? = null
        set(value) {
            field = value
            invalidate()
        }

    fun look(look: CursorLook) {
        if (picture === look.picture && hidden == look.hidden && shape == shapeOf(look.shape)) return
        picture = look.picture
        hotX = look.hotX
        hotY = look.hotY
        hidden = look.hidden
        shape = shapeOf(look.shape)
        invalidate()
    }

    private fun shapeOf(shape: CursorShape) =
        when (shape) {
            CursorShape.TEXT, CursorShape.VERTICAL_TEXT -> Shape.TEXT
            CursorShape.POINTER, CursorShape.GRAB, CursorShape.GRABBING -> Shape.HAND
            CursorShape.CROSSHAIR, CursorShape.CELL, CursorShape.ZOOM_IN, CursorShape.ZOOM_OUT -> Shape.CROSS
            CursorShape.WAIT, CursorShape.PROGRESS -> Shape.WAIT
            CursorShape.NOT_ALLOWED, CursorShape.NO_DROP -> Shape.FORBIDDEN
            CursorShape.MOVE, CursorShape.ALL_SCROLL -> Shape.MOVE
            CursorShape.E_RESIZE, CursorShape.W_RESIZE, CursorShape.EW_RESIZE, CursorShape.COL_RESIZE -> Shape.HORIZONTAL
            CursorShape.N_RESIZE, CursorShape.S_RESIZE, CursorShape.NS_RESIZE, CursorShape.ROW_RESIZE -> Shape.VERTICAL
            CursorShape.NW_RESIZE, CursorShape.SE_RESIZE, CursorShape.NWSE_RESIZE -> Shape.DIAGONAL
            CursorShape.NE_RESIZE, CursorShape.SW_RESIZE, CursorShape.NESW_RESIZE -> Shape.ANTI_DIAGONAL
            else -> Shape.ARROW
        }


    var x0 = 0f
        private set
    var y0 = 0f
        private set
    var shape = Shape.ARROW
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val edge =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
        }
    private val arrow = Path()
    private val twoWay = Path()
    private val beam = Path()
    private val hand = Path()
    private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val line =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        build()
    }

    fun build() {
        val s = style.density
        edge.strokeWidth = 1.4f * s
        arrow.reset()
        arrow.moveTo(0f, 0f)
        arrow.lineTo(0f, 17f * s)
        arrow.lineTo(4.3f * s, 13.2f * s)
        arrow.lineTo(7.2f * s, 19.6f * s)
        arrow.lineTo(9.9f * s, 18.4f * s)
        arrow.lineTo(7.1f * s, 12.2f * s)
        arrow.lineTo(12.6f * s, 12.2f * s)
        arrow.close()
        twoWay.reset()
        val l = 9f * s
        val w = 2.2f * s
        val h = 4.6f * s
        twoWay.moveTo(-l, 0f)
        twoWay.lineTo(-l + h, -h)
        twoWay.lineTo(-l + h, -w)
        twoWay.lineTo(l - h, -w)
        twoWay.lineTo(l - h, -h)
        twoWay.lineTo(l, 0f)
        twoWay.lineTo(l - h, h)
        twoWay.lineTo(l - h, w)
        twoWay.lineTo(-l + h, w)
        twoWay.lineTo(-l + h, h)
        twoWay.close()
        beam.reset()
        beam.moveTo(-3.4f * s, -8.5f * s)
        beam.quadTo(-0.6f * s, -8.5f * s, 0f, -7f * s)
        beam.quadTo(0.6f * s, -8.5f * s, 3.4f * s, -8.5f * s)
        beam.moveTo(0f, -7f * s)
        beam.lineTo(0f, 7f * s)
        beam.moveTo(-3.4f * s, 8.5f * s)
        beam.quadTo(-0.6f * s, 8.5f * s, 0f, 7f * s)
        beam.quadTo(0.6f * s, 8.5f * s, 3.4f * s, 8.5f * s)
        hand.reset()
        fun part(
            left: Float,
            top: Float,
            right: Float,
            bottom: Float,
            turned: Float = 0f,
        ) {
            val r = minOf(right - left, bottom - top) / 2
            val p = Path().apply { addRoundRect(left * s, top * s, right * s, bottom * s, r * s, r * s, Path.Direction.CW) }
            if (turned != 0f) p.transform(Matrix().apply { setRotate(turned, left * s, bottom * s) })
            hand.op(p, Path.Op.UNION)
        }
        part(-1.6f, -0.6f, 1.6f, 13f)
        part(1.2f, 5.6f, 4.4f, 13f)
        part(4f, 6.4f, 7.2f, 13f)
        part(6.6f, 7.4f, 9.6f, 14f)
        part(-1.6f, 8.6f, 9.6f, 17.6f)
        part(-3.4f, 7.6f, -0.2f, 15f, -32f)
    }

    fun moveTo(
        x: Float,
        y: Float,
    ) {
        x0 = x
        y0 = y
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate(x0, y0)
        carried?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        val own = picture
        when {
            hidden -> Unit
            own != null -> canvas.drawBitmap(own, -hotX, -hotY, null)
            else -> drawShape(canvas)
        }
        canvas.restore()
    }

    private fun outlined(
        canvas: Canvas,
        path: Path,
        width: Float,
    ) {
        line.color = Color.WHITE
        line.strokeWidth = width + 2f * style.density
        canvas.drawPath(path, line)
        line.color = Color.BLACK
        line.strokeWidth = width
        canvas.drawPath(path, line)
    }

    private fun drawShape(canvas: Canvas) {
        val s = style.density
        when (shape) {
            Shape.TEXT -> outlined(canvas, beam, 1.3f * s)
            Shape.HAND -> {
                canvas.drawPath(hand, light)
                line.color = Color.BLACK
                line.strokeWidth = 1.2f * s
                canvas.drawPath(hand, line)
            }
            Shape.CROSS -> outlined(canvas, Path().apply { moveTo(-8 * s, 0f); lineTo(8 * s, 0f); moveTo(0f, -8 * s); lineTo(0f, 8 * s) }, 1.3f * s)
            Shape.WAIT -> outlined(canvas, Path().apply { addArc(-7 * s, -7 * s, 7 * s, 7 * s, -90f, 270f) }, 2.4f * s)
            Shape.FORBIDDEN -> outlined(canvas, Path().apply { addCircle(0f, 0f, 7 * s, Path.Direction.CW); moveTo(-5 * s, -5 * s); lineTo(5 * s, 5 * s) }, 2.2f * s)
            Shape.ARROW -> {
                canvas.drawPath(arrow, fill)
                canvas.drawPath(arrow, edge)
            }
            else -> {
                canvas.rotate(
                    when (shape) {
                        Shape.VERTICAL -> 90f
                        Shape.DIAGONAL -> 45f
                        Shape.ANTI_DIAGONAL -> -45f
                        else -> 0f
                    },
                )
                canvas.drawPath(twoWay, fill)
                canvas.drawPath(twoWay, edge)
                if (shape == Shape.MOVE) {
                    canvas.rotate(90f)
                    canvas.drawPath(twoWay, fill)
                    canvas.drawPath(twoWay, edge)
                }
            }
        }
    }
}

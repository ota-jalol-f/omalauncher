package dev.omalauncher.ui.desk.chrome

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View

@SuppressLint("ViewConstructor")
class DeskSlider(
    private val style: DeskStyle,
    private val range: IntRange,
    private val step: Int,
    value: Int,
    private val moved: (Int) -> Unit,
    private val done: (Int) -> Unit,
) : View(style.context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var value = snap(value.toFloat())
        private set

    fun show(now: Int) {
        if (isPressed || now == value) return
        value = snap(now.toFloat())
        invalidate()
    }

    private fun snap(v: Float) = (range.first + Math.round((v - range.first) / step) * step).coerceIn(range)

    private val knob get() = style.dp(9).toFloat()

    private fun set(x: Float) {
        val next = snap(range.first + (x - knob) / (width - 2 * knob) * (range.last - range.first))
        if (next == value) return
        value = next
        invalidate()
        moved(next)
    }

    override fun onDraw(canvas: Canvas) {
        val y = height / 2f
        val at = knob + (value - range.first) / (range.last - range.first).toFloat() * (width - 2 * knob)
        val half = style.dp(2f).toFloat()
        paint.color = 0x33FFFFFF
        canvas.drawRoundRect(knob, y - half, width - knob, y + half, half, half, paint)
        paint.color = style.accent
        canvas.drawRoundRect(knob, y - half, at, y + half, half, half, paint)
        paint.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(at, y, knob - style.dp(1), paint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent.requestDisallowInterceptTouchEvent(true)
                isPressed = true
                set(e.x)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                done(value)
            }
        }
        return true
    }
}

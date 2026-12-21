package dev.omalauncher.ui.desk.chrome

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

class Glyph(
    private val kind: Kind,
    private val color: Int,
    private val weight: Float = 1.6f,
) : Drawable() {
    enum class Kind { CLOSE, MINUS, PLUS, EXPAND, SHRINK, SCREEN_WHOLE, SELECTION, SHARE, COPY, SEARCH, SOUND, GRID, FOLDER, FILE, TERMINAL, GEAR, BACK, FORWARD, UP, DOWN, BATTERY, KEYBOARD, WINDOWS, SCREEN, CHEVRON, CHECK, HOME, TRASH, DOTS, ROTATE, WIFI, MOBILE, WIRED, BLUETOOTH }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = this@Glyph.color
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = this@Glyph.color }
    var level = 1f
        set(value) {
            field = value
            invalidateSelf()
        }

    private fun triangle(
        canvas: Canvas,
        x: Float,
        y: Float,
        leg: Float,
    ) {
        val t = Path()
        t.moveTo(x, y)
        t.lineTo(x + leg, y)
        t.lineTo(x, y + leg)
        t.close()
        canvas.drawPath(t, fill)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val s = minOf(b.width(), b.height()) / 24f
        canvas.save()
        canvas.translate(b.exactCenterX() - 12 * s, b.exactCenterY() - 12 * s)
        canvas.scale(s, s)
        paint.strokeWidth = weight
        val p = Path()
        when (kind) {
            Kind.CLOSE -> {
                p.moveTo(7f, 7f); p.lineTo(17f, 17f); p.moveTo(17f, 7f); p.lineTo(7f, 17f)
            }
            Kind.MINUS -> {
                p.moveTo(6f, 12f); p.lineTo(18f, 12f)
            }
            Kind.PLUS -> {
                p.moveTo(6f, 12f); p.lineTo(18f, 12f); p.moveTo(12f, 6f); p.lineTo(12f, 18f)
            }
            Kind.EXPAND -> {
                triangle(canvas, 6.4f, 6.4f, 8.8f)
                triangle(canvas, 17.6f, 17.6f, -8.8f)
            }
            Kind.SHRINK -> {
                triangle(canvas, 11f, 11f, -7.4f)
                triangle(canvas, 13f, 13f, 7.4f)
            }
            Kind.SCREEN_WHOLE -> {
                p.addRoundRect(3f, 5f, 21f, 17f, 2f, 2f, Path.Direction.CW); p.moveTo(9f, 20.5f); p.lineTo(15f, 20.5f)
            }
            Kind.SELECTION -> {
                for (x in listOf(4f, 20f)) for (y in listOf(5f, 19f)) {
                    val dx = if (x < 12f) 4.5f else -4.5f
                    val dy = if (y < 12f) 4.5f else -4.5f
                    p.moveTo(x + dx, y); p.lineTo(x, y); p.lineTo(x, y + dy)
                }
            }
            Kind.SHARE -> {
                p.moveTo(12f, 14f); p.lineTo(12f, 3.5f); p.moveTo(8.5f, 7f); p.lineTo(12f, 3.5f); p.lineTo(15.5f, 7f)
                p.moveTo(8f, 10.5f); p.lineTo(5.5f, 10.5f); p.lineTo(5.5f, 20f); p.lineTo(18.5f, 20f); p.lineTo(18.5f, 10.5f); p.lineTo(16f, 10.5f)
            }
            Kind.COPY -> {
                p.addRoundRect(8.5f, 8.5f, 20f, 20f, 2f, 2f, Path.Direction.CW); p.moveTo(15.5f, 8.5f); p.lineTo(15.5f, 4f); p.lineTo(4f, 4f); p.lineTo(4f, 15.5f); p.lineTo(8.5f, 15.5f)
            }
            Kind.SEARCH -> {
                p.addCircle(10.5f, 10.5f, 6f, Path.Direction.CW); p.moveTo(15f, 15f); p.lineTo(20f, 20f)
            }
            Kind.SOUND -> {
                p.moveTo(4f, 9.5f); p.lineTo(7.5f, 9.5f); p.lineTo(12f, 5.5f); p.lineTo(12f, 18.5f); p.lineTo(7.5f, 14.5f); p.lineTo(4f, 14.5f); p.close()
                if (level <= 0f) {
                    p.moveTo(4f, 4f); p.lineTo(20f, 20f)
                } else {
                    p.moveTo(14.4f, 9.8f); p.quadTo(15.8f, 12f, 14.4f, 14.2f)
                }
                if (level > 1 / 3f) {
                    p.moveTo(16.8f, 7.8f); p.quadTo(19.4f, 12f, 16.8f, 16.2f)
                }
                if (level > 2 / 3f) {
                    p.moveTo(19.2f, 5.8f); p.quadTo(23f, 12f, 19.2f, 18.2f)
                }
            }
            Kind.WIFI -> {
                canvas.drawCircle(12f, 18.5f, 1.4f, fill)
                for ((i, r) in listOf(5f, 9f, 13f).withIndex()) {
                    if (level > 0f && level <= i / 3f) continue
                    p.addArc(RectF(12f - r, 19f - r, 12f + r, 19f + r), 225f, 90f)
                }
                if (level <= 0f) {
                    p.moveTo(4f, 4f); p.lineTo(20f, 20f)
                }
            }
            Kind.MOBILE -> {
                for (i in 0..3) {
                    val bar = RectF(4.5f + i * 4.2f, 17.5f - (i + 1) * 3.2f, 6.9f + i * 4.2f, 18.5f)
                    if (level > i / 4f) canvas.drawRoundRect(bar, 0.8f, 0.8f, fill) else p.addRoundRect(bar, 0.8f, 0.8f, Path.Direction.CW)
                }
            }
            Kind.BLUETOOTH -> {
                p.moveTo(7f, 8f); p.lineTo(16.5f, 15.5f); p.lineTo(12f, 19.5f); p.lineTo(12f, 4.5f); p.lineTo(16.5f, 8.5f); p.lineTo(7f, 16f)
                if (level <= 0f) {
                    p.moveTo(4f, 4f); p.lineTo(20f, 20f)
                }
            }
            Kind.WIRED -> {
                p.addRoundRect(RectF(9f, 3.5f, 15f, 9.5f), 1f, 1f, Path.Direction.CW)
                p.moveTo(12f, 9.5f); p.lineTo(12f, 13f); p.moveTo(5.5f, 16f); p.lineTo(5.5f, 13f); p.lineTo(18.5f, 13f); p.lineTo(18.5f, 16f)
                p.addRoundRect(RectF(3f, 16f, 8f, 20.5f), 1f, 1f, Path.Direction.CW); p.addRoundRect(RectF(16f, 16f, 21f, 20.5f), 1f, 1f, Path.Direction.CW)
            }
            Kind.GRID -> {
                for (r in 0..2) for (c in 0..2) canvas.drawCircle(6f + c * 6f, 6f + r * 6f, 1.7f, fill)
            }
            Kind.FOLDER -> {
                p.moveTo(3.5f, 7f); p.lineTo(3.5f, 18f); p.lineTo(20.5f, 18f); p.lineTo(20.5f, 8.5f); p.lineTo(11.5f, 8.5f); p.lineTo(9.5f, 6f); p.lineTo(3.5f, 6f); p.close()
            }
            Kind.FILE -> {
                p.moveTo(6f, 3.5f); p.lineTo(14f, 3.5f); p.lineTo(18.5f, 8f); p.lineTo(18.5f, 20.5f); p.lineTo(6f, 20.5f); p.close(); p.moveTo(14f, 3.5f); p.lineTo(14f, 8f); p.lineTo(18.5f, 8f)
            }
            Kind.TERMINAL -> {
                p.addRoundRect(RectF(3f, 4.5f, 21f, 19.5f), 2.5f, 2.5f, Path.Direction.CW); p.moveTo(7f, 9.5f); p.lineTo(10f, 12f); p.lineTo(7f, 14.5f); p.moveTo(12f, 15f); p.lineTo(17f, 15f)
            }
            Kind.GEAR -> {
                p.addCircle(12f, 12f, 3f, Path.Direction.CW)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    p.moveTo(12f + 6f * Math.cos(a).toFloat(), 12f + 6f * Math.sin(a).toFloat())
                    p.lineTo(12f + 8.5f * Math.cos(a).toFloat(), 12f + 8.5f * Math.sin(a).toFloat())
                }
                p.addCircle(12f, 12f, 6f, Path.Direction.CW)
            }
            Kind.BACK -> {
                p.moveTo(14.5f, 6f); p.lineTo(8.5f, 12f); p.lineTo(14.5f, 18f)
            }
            Kind.FORWARD, Kind.CHEVRON -> {
                p.moveTo(9.5f, 6f); p.lineTo(15.5f, 12f); p.lineTo(9.5f, 18f)
            }
            Kind.DOWN -> {
                p.moveTo(6f, 9.5f); p.lineTo(12f, 15.5f); p.lineTo(18f, 9.5f)
            }
            Kind.UP -> {
                p.moveTo(6f, 14.5f); p.lineTo(12f, 8.5f); p.lineTo(18f, 14.5f)
            }
            Kind.BATTERY -> {
                p.addRoundRect(RectF(3f, 8f, 19f, 16f), 2f, 2f, Path.Direction.CW); p.moveTo(21f, 10.5f); p.lineTo(21f, 13.5f)
                canvas.drawRoundRect(RectF(5f, 10f, 5f + 12f * level.coerceIn(0f, 1f), 14f), 1f, 1f, fill)
            }
            Kind.KEYBOARD -> {
                p.addRoundRect(RectF(2.5f, 6f, 21.5f, 18f), 2f, 2f, Path.Direction.CW)
                for (c in 0..4) canvas.drawCircle(6f + c * 3f, 10f, 0.9f, fill)
                for (c in 0..4) canvas.drawCircle(6f + c * 3f, 13f, 0.9f, fill)
                p.moveTo(8f, 15.8f); p.lineTo(16f, 15.8f)
            }
            Kind.WINDOWS -> {
                p.addRoundRect(RectF(3f, 6f, 15f, 15f), 1.5f, 1.5f, Path.Direction.CW); p.moveTo(9f, 18f); p.lineTo(21f, 18f); p.lineTo(21f, 9f)
            }
            Kind.SCREEN -> {
                p.addRoundRect(RectF(7f, 2.5f, 17f, 21.5f), 2.5f, 2.5f, Path.Direction.CW); p.moveTo(10.5f, 18.5f); p.lineTo(13.5f, 18.5f)
            }
            Kind.CHECK -> {
                p.moveTo(5.5f, 12.5f); p.lineTo(10f, 17f); p.lineTo(18.5f, 7.5f)
            }
            Kind.HOME -> {
                p.moveTo(4f, 11f); p.lineTo(12f, 4f); p.lineTo(20f, 11f); p.moveTo(6.5f, 9.5f); p.lineTo(6.5f, 19.5f); p.lineTo(17.5f, 19.5f); p.lineTo(17.5f, 9.5f)
            }
            Kind.TRASH -> {
                p.moveTo(4.5f, 7f); p.lineTo(19.5f, 7f); p.moveTo(9.5f, 7f); p.lineTo(9.5f, 4.5f); p.lineTo(14.5f, 4.5f); p.lineTo(14.5f, 7f)
                p.moveTo(6.5f, 7f); p.lineTo(7.5f, 20f); p.lineTo(16.5f, 20f); p.lineTo(17.5f, 7f)
            }
            Kind.ROTATE -> {
                val phone = Path().apply { addRoundRect(RectF(8.2f, 5f, 15.8f, 19f), 1.8f, 1.8f, Path.Direction.CW) }
                p.addPath(phone, android.graphics.Matrix().apply { setRotate(45f, 12f, 12f) })
                p.moveTo(14.5f, 2f); p.quadTo(21f, 3f, 22f, 9.5f); p.moveTo(19.6f, 7.6f); p.lineTo(22f, 9.8f); p.lineTo(23.6f, 7f)
                p.moveTo(9.5f, 22f); p.quadTo(3f, 21f, 2f, 14.5f); p.moveTo(4.4f, 16.4f); p.lineTo(2f, 14.2f); p.lineTo(0.4f, 17f)
            }
            Kind.DOTS -> {
                for (c in 0..2) canvas.drawCircle(6f + c * 6f, 12f, 1.6f, fill)
            }
        }
        canvas.drawPath(p, paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        fill.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        fill.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

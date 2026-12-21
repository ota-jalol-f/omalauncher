package dev.omalauncher.ui.desk.chrome

import android.graphics.Canvas
import android.graphics.Paint

class WindowShadow(
    private val style: DeskStyle,
) {
    private val far = Paint(Paint.ANTI_ALIAS_FLAG)
    private val near = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        strength(false)
    }

    fun strength(front: Boolean) {
        far.color = style.chrome
        near.color = style.chrome
        if (front) far.setShadowLayer(style.density * 26f, 0f, style.density * 11f, 0x8C000000.toInt()) else far.setShadowLayer(style.density * 14f, 0f, style.density * 5f, 0x5C000000)
        near.setShadowLayer(style.density * 1.5f, 0f, 0f, 0x99000000.toInt())
    }

    fun draw(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float,
    ) {
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, far)
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, near)
    }
}

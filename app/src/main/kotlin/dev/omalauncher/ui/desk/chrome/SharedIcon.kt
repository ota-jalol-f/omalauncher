package dev.omalauncher.ui.desk.chrome

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

class SharedIcon(
    private val icon: Drawable,
) : Drawable() {
    override fun draw(canvas: Canvas) {
        icon.bounds = bounds
        icon.draw(canvas)
    }

    override fun setAlpha(alpha: Int) = Unit

    override fun setColorFilter(filter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

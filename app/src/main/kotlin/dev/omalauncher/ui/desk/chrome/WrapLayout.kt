package dev.omalauncher.ui.desk.chrome

import android.content.Context
import android.view.ViewGroup

class WrapLayout(
    context: Context,
    private val gap: Int,
) : ViewGroup(context) {
    private fun arrange(
        width: Int,
        place: Boolean,
    ): Int {
        var x = 0
        var y = 0
        var tall = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (x > 0 && x + c.measuredWidth > width) {
                x = 0
                y += tall + gap
                tall = 0
            }
            if (place) c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
            x += c.measuredWidth + gap
            tall = maxOf(tall, c.measuredHeight)
        }
        return y + tall
    }

    override fun onMeasure(
        widthSpec: Int,
        heightSpec: Int,
    ) {
        val width = MeasureSpec.getSize(widthSpec)
        for (i in 0 until childCount) measureChild(getChildAt(i), widthSpec, heightSpec)
        setMeasuredDimension(width, arrange(width, false))
    }

    override fun onLayout(
        changed: Boolean,
        l: Int,
        t: Int,
        r: Int,
        b: Int,
    ) {
        arrange(r - l, true)
    }
}

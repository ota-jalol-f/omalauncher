package dev.omalauncher.ui.desk.chrome

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.TextView
import androidx.compose.ui.graphics.toArgb
import dev.omalauncher.theme.Palette

class DeskStyle(
    val context: Context,
    var scale: Float = 1f,
) {
    val density get() = context.resources.displayMetrics.density * scale

    fun dp(value: Float) = Math.round(value * density)

    fun dp(value: Int) = dp(value.toFloat())

    val accent get() = Palette.accent.toArgb()
    val text = 0xFFEDEDF0.toInt()
    val textDim = 0xFF9A9AA4.toInt()
    val textFaint = 0xFF6B6B75.toInt()
    val panel = 0xF0202127.toInt()
    val panelSolid = 0xFF1D1E23.toInt()
    val chrome = 0xFF25262C.toInt()
    val chromeFocused = 0xFF2C2D34.toInt()
    val line = 0x22FFFFFF
    val edge = 0x48FFFFFF
    val hover = 0x1FFFFFFF
    val selected get() = (accent and 0x00FFFFFF) or 0x55000000
    val red = 0xFFFF5F57.toInt()
    val yellow = 0xFFFEBC2E.toInt()
    val green = 0xFF28C840.toInt()
    val bar = 0xCC131317.toInt()

    val regular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    val medium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    fun round(
        color: Int,
        radius: Float,
        stroke: Int = 0,
    ) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != 0) setStroke(maxOf(1, dp(1f) / 2), stroke)
    }

    fun pressable(
        color: Int,
        radius: Float,
    ) = RippleDrawable(ColorStateList.valueOf(hover), round(color, radius), round(Color.WHITE, radius))

    fun text(
        value: CharSequence,
        size: Float = 13f,
        color: Int = text,
        bold: Boolean = false,
    ) = TextView(context).apply {
        this.text = value
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size * density)
        setTextColor(color)
        typeface = if (bold) medium else regular
        includeFontPadding = false
        isSingleLine = true
        ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
    }

    fun hoverable(view: View, radius: Float, rest: Int = Color.TRANSPARENT) {
        view.background = round(rest, radius)
        view.setOnHoverListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_HOVER_ENTER -> v.background = round(blend(rest, hover), radius)
                android.view.MotionEvent.ACTION_HOVER_EXIT -> v.background = round(rest, radius)
            }
            false
        }
    }

    companion object {
        fun blend(
            base: Int,
            over: Int,
        ): Int {
            val a = Color.alpha(over) / 255f
            if (Color.alpha(base) == 0) return over
            return Color.argb(
                maxOf(Color.alpha(base), Color.alpha(over)),
                (Color.red(base) * (1 - a) + Color.red(over) * a).toInt(),
                (Color.green(base) * (1 - a) + Color.green(over) * a).toInt(),
                (Color.blue(base) * (1 - a) + Color.blue(over) * a).toInt(),
            )
        }
    }
}

package dev.omalauncher.ui.desk

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.omalauncher.R

@SuppressLint("ViewConstructor")
class KeepResolution(
    screen: DeskScreen,
) : FrameLayout(screen.context) {
    private val style = screen.style
    private val left: TextView

    init {
        elevation = style.dp(90).toFloat()
        setBackgroundColor(0x66000000)
        isClickable = true
        val card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.background = style.round(style.panelSolid, 14f, style.line)
        card.setPadding(style.dp(24), style.dp(20), style.dp(20), style.dp(18))
        card.addView(style.text(context.getString(R.string.desk_resolution_ask), 16f, style.text, bold = true))
        left = style.text("", 13f, style.textDim)
        left.setPadding(0, style.dp(8), 0, style.dp(20))
        card.addView(left)
        val buttons = LinearLayout(context)
        buttons.gravity = Gravity.END
        buttons.addView(button(R.string.desk_resolution_back, false) { screen.host.monitorMode.goBack() })
        buttons.addView(button(R.string.desk_resolution_keep, true) { screen.host.monitorMode.keep() })
        card.addView(buttons, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.minimumWidth = style.dp(360)
        addView(card, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    fun countdown(seconds: Int) {
        left.text = context.getString(R.string.desk_resolution_countdown, seconds)
    }

    private fun button(
        label: Int,
        primary: Boolean,
        click: () -> Unit,
    ): View =
        style.text(context.getString(label), 13f, if (primary) 0xFFFFFFFF.toInt() else style.text, bold = primary).apply {
            gravity = Gravity.CENTER
            background = style.round(if (primary) style.accent else 0x22FFFFFF, 7f)
            setPadding(style.dp(16), 0, style.dp(16), 0)
            setOnClickListener { click() }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, style.dp(30)).apply { leftMargin = style.dp(8) }
        }
}

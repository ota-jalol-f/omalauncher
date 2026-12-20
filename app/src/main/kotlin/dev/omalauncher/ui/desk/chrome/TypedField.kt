package dev.omalauncher.ui.desk.chrome

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

class TypedField(
    private val style: DeskStyle,
    size: Float,
    hint: CharSequence,
    clicked: () -> Unit,
) : LinearLayout(style.context) {
    private val typed: TextView = style.text("", size, style.text)
    private val empty: TextView = style.text(hint, size, style.textFaint)

    init {
        gravity = Gravity.CENTER_VERTICAL
        addView(typed, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        val caret = View(context)
        caret.setBackgroundColor(style.accent)
        addView(caret, LayoutParams(maxOf(2, style.dp(1.5f)), style.dp(size * 1.2f)).apply { setMargins(style.dp(1), 0, style.dp(1), 0) })
        addView(empty, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        setOnClickListener { clicked() }
    }

    fun show(text: CharSequence) {
        typed.text = text
        empty.visibility = if (text.isEmpty()) View.VISIBLE else View.GONE
    }
}

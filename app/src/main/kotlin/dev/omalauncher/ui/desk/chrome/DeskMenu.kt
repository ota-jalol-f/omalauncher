package dev.omalauncher.ui.desk.chrome

import android.annotation.SuppressLint
import android.graphics.Rect
import android.view.Gravity
import android.text.BidiFormatter
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout

class MenuItem(
    val label: String,
    val checked: Boolean = false,
    val enabled: Boolean = true,
    val separatorBefore: Boolean = false,
    val own: View? = null,
    val action: () -> Unit = {},
)

@SuppressLint("ViewConstructor")
class DeskMenu(
    private val style: DeskStyle,
    private val host: FrameLayout,
    private val onDismiss: () -> Unit = {},
) : FrameLayout(style.context) {
    private val list = LinearLayout(context)
    private val bidi = BidiFormatter.getInstance(context.resources.configuration.locales[0])

    init {
        elevation = style.dp(60).toFloat()
        setOnClickListener { dismiss() }
        list.orientation = LinearLayout.VERTICAL
        list.background = style.round(style.panel, 10f, style.line)
        list.elevation = style.dp(18).toFloat()
        list.setPadding(style.dp(5), style.dp(5), style.dp(5), style.dp(5))
        list.isClickable = true
    }

    fun show(
        items: List<MenuItem>,
        anchor: Rect,
        below: Boolean = true,
        width: Int = style.dp(240),
    ) {
        list.removeAllViews()
        for (item in items) {
            if (item.separatorBefore && list.childCount > 0) {
                list.addView(View(context).apply { setBackgroundColor(style.line) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxOf(1, style.dp(1) / 2)).apply { setMargins(style.dp(8), style.dp(4), style.dp(8), style.dp(4)) })
            }
            if (item.own != null) {
                list.addView(item.own, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, style.dp(34)).apply { setMargins(style.dp(6), 0, style.dp(6), 0) })
                continue
            }
            val row = LinearLayout(context)
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(style.dp(8), 0, style.dp(12), 0)
            val check = ImageView(context)
            if (item.checked) check.setImageDrawable(Glyph(Glyph.Kind.CHECK, style.text, 2f))
            row.addView(check, LinearLayout.LayoutParams(style.dp(16), style.dp(16)).apply { rightMargin = style.dp(8) })
            val label = style.text(bidi.unicodeWrap(item.label), 13f, if (item.enabled) style.text else style.textFaint)
            row.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (item.enabled) {
                style.hoverable(row, 6f)
                row.setOnClickListener {
                    dismiss()
                    item.action()
                }
            }
            list.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, style.dp(30)))
        }
        if (parent == null) host.addView(this, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        if (list.parent == null) addView(list, LayoutParams(width, LayoutParams.WRAP_CONTENT))
        list.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(host.height, MeasureSpec.AT_MOST))
        val h = list.measuredHeight
        val margin = style.dp(6)
        val left = anchor.left.coerceIn(margin, maxOf(margin, host.width - width - margin))
        val top =
            if (below) {
                (anchor.bottom + style.dp(4)).let { if (it + h > host.height - margin) anchor.top - h - style.dp(4) else it }
            } else {
                anchor.top - h - style.dp(4)
            }.coerceIn(margin, maxOf(margin, host.height - h - margin))
        list.x = left.toFloat()
        list.y = top.toFloat()
    }

    fun dismiss() {
        (parent as? FrameLayout)?.removeView(this)
        onDismiss()
    }

    val showing get() = parent != null
}

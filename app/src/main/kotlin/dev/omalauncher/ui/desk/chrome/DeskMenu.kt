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
    val more: ((List<MenuItem>) -> Unit) -> Unit = NONE,
    val action: () -> Unit = {},
) {
    val opens get() = more !== NONE

    private companion object {
        val NONE: ((List<MenuItem>) -> Unit) -> Unit = {}
    }
}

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

    private var sub: LinearLayout? = null
    private var subOf: View? = null
    private var width = 0

    fun show(
        items: List<MenuItem>,
        anchor: Rect,
        below: Boolean = true,
        width: Int = style.dp(240),
    ) {
        this.width = width
        closeSub()
        fill(list, items, nested = false)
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

    private fun fill(
        into: LinearLayout,
        items: List<MenuItem>,
        nested: Boolean,
    ) {
        into.removeAllViews()
        for (item in items) {
            if (item.separatorBefore && into.childCount > 0) {
                into.addView(View(context).apply { setBackgroundColor(style.line) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, maxOf(1, style.dp(1) / 2)).apply { setMargins(style.dp(8), style.dp(4), style.dp(8), style.dp(4)) })
            }
            if (item.own != null) {
                into.addView(item.own, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, style.dp(34)).apply { setMargins(style.dp(6), 0, style.dp(6), 0) })
                continue
            }
            val row = LinearLayout(context)
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(style.dp(8), 0, style.dp(if (item.opens) 6 else 12), 0)
            val check = ImageView(context)
            if (item.checked) check.setImageDrawable(Glyph(Glyph.Kind.CHECK, style.text, 2f))
            row.addView(check, LinearLayout.LayoutParams(style.dp(16), style.dp(16)).apply { rightMargin = style.dp(8) })
            val label = style.text(bidi.unicodeWrap(item.label), 13f, if (item.enabled) style.text else style.textFaint)
            row.addView(label, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (item.opens) row.addView(ImageView(context).apply { setImageDrawable(Glyph(Glyph.Kind.CHEVRON, style.textDim)) }, LinearLayout.LayoutParams(style.dp(14), style.dp(14)))
            if (item.enabled) {
                row.background = style.round(0, 6f)
                row.setOnHoverListener { v, e ->
                    when (e.actionMasked) {
                        android.view.MotionEvent.ACTION_HOVER_ENTER -> {
                            v.background = style.round(DeskStyle.blend(0, style.hover), 6f)
                            if (!nested && subOf !== v) if (item.opens) openSub(item, v) else closeSub()
                        }
                        android.view.MotionEvent.ACTION_HOVER_EXIT -> if (subOf !== v) v.background = style.round(0, 6f)
                    }
                    false
                }
                row.setOnClickListener {
                    if (item.opens) {
                        if (subOf !== row) openSub(item, row)
                        return@setOnClickListener
                    }
                    dismiss()
                    item.action()
                }
            }
            into.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, style.dp(30)))
        }
    }

    private fun openSub(
        item: MenuItem,
        row: View,
    ) {
        closeSub()
        val panel = LinearLayout(context)
        panel.orientation = LinearLayout.VERTICAL
        panel.background = style.round(style.panel, 10f, style.line)
        panel.elevation = style.dp(20).toFloat()
        panel.setPadding(style.dp(5), style.dp(5), style.dp(5), style.dp(5))
        panel.isClickable = true
        sub = panel
        subOf = row
        item.more { items ->
            post {
                if (sub !== panel) return@post
                fill(panel, items, nested = true)
                if (panel.parent == null) addView(panel, LayoutParams(width, LayoutParams.WRAP_CONTENT))
                panel.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(host.height, MeasureSpec.AT_MOST))
                val margin = style.dp(6)
                val right = list.x + list.width - style.dp(4)
                panel.x = if (right + width <= host.width - margin) right else list.x - width + style.dp(4)
                panel.y = (list.y + row.top - style.dp(5)).coerceIn(margin.toFloat(), maxOf(margin, host.height - panel.measuredHeight - margin).toFloat())
            }
        }
    }

    private fun closeSub() {
        sub?.let(::removeView)
        subOf?.background = style.round(0, 6f)
        sub = null
        subOf = null
    }

    fun dismiss() {
        (parent as? FrameLayout)?.removeView(this)
        onDismiss()
    }

    val showing get() = parent != null
}

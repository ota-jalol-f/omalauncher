package dev.omalauncher.ui.desk

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import dev.omalauncher.R
import dev.omalauncher.ui.desk.chrome.DeskStyle
import dev.omalauncher.ui.desk.chrome.SharedIcon

@SuppressLint("ViewConstructor")
class WindowPanel(
    private val screen: DeskScreen,
    private val tallest: Float,
    private val picked: (DeskWindow?) -> Unit,
) : FrameLayout(screen.context) {
    private val style: DeskStyle = screen.style
    private val panel = LinearLayout(context)
    private val cards = ArrayList<View>()
    private var order: List<DeskWindow> = emptyList()
    var index = -1
        private set

    init {
        elevation = style.dp(58).toFloat()
        panel.orientation = LinearLayout.VERTICAL
        panel.gravity = Gravity.CENTER
        panel.background = style.round(GLASS, 20f, 0x55FFFFFF)
        panel.elevation = style.dp(24).toFloat()
        panel.setPadding(style.dp(PADDING), style.dp(PADDING), style.dp(PADDING), style.dp(PADDING))
        panel.isClickable = true
        addView(panel, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        setOnClickListener { picked(null) }
    }

    fun open(
        windows: List<DeskWindow>,
        selected: Int,
    ) {
        order = windows
        index = selected
        refresh()
    }

    fun step(delta: Int) {
        if (order.isEmpty()) return
        index = Math.floorMod(index + delta, order.size)
        highlight()
    }

    fun chosen() = order.getOrNull(index)

    fun refresh() {
        panel.removeAllViews()
        cards.clear()
        if (order.isEmpty()) {
            panel.addView(style.text(context.getString(R.string.desk_no_windows), 14f, style.textDim).apply { setPadding(style.dp(24), style.dp(16), style.dp(24), style.dp(16)) })
            return
        }
        val inset = style.dp(8)
        val label = style.dp(24)
        val flow =
            DeskLayout.flow(
                order.map(::aspect),
                (screen.root.width * 0.9f).toInt() - 2 * style.dp(PADDING),
                (screen.root.height * 0.86f).toInt() - 2 * style.dp(PADDING),
                (screen.root.height * tallest).toInt(),
                style.dp(60),
                2 * inset + style.dp(4),
                label + 2 * inset,
            )
        for (range in flow.rows) {
            val row = LinearLayout(context)
            row.gravity = Gravity.CENTER
            for (i in range) row.addView(card(i, flow.widths[i], flow.height, label, inset), LinearLayout.LayoutParams(flow.widths[i] + 2 * inset, flow.height + label + 2 * inset).apply { setMargins(style.dp(2), style.dp(2), style.dp(2), style.dp(2)) })
            panel.addView(row)
        }
        highlight()
    }

    private fun aspect(w: DeskWindow): Float {
        val snap = w.snapshot
        if (snap != null && snap.height > 0) return snap.width / snap.height.toFloat()
        val r = w.contentRect()
        return if (r.width() > 0 && r.height() > 0) r.width() / r.height().toFloat() else 1.6f
    }

    private fun card(
        i: Int,
        width: Int,
        height: Int,
        label: Int,
        inset: Int,
    ): View {
        val w = order[i]
        val card = LinearLayout(context)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(inset, inset, inset, inset)
        val head = LinearLayout(context)
        head.gravity = Gravity.CENTER_VERTICAL
        head.addView(ImageView(context).apply { setImageDrawable(w.content.icon?.let(::SharedIcon)) }, LinearLayout.LayoutParams(style.dp(16), style.dp(16)).apply { rightMargin = style.dp(6) })
        head.addView(style.text(w.title.text, 12f, style.text), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(head, LinearLayout.LayoutParams(width, label))
        val thumb = ImageView(context)
        val snap = w.snapshot
        if (snap != null) {
            thumb.setImageBitmap(snap)
            thumb.scaleType = ImageView.ScaleType.FIT_XY
        } else {
            thumb.setImageDrawable(w.content.icon?.let(::SharedIcon))
            thumb.scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        thumb.background = style.round(0xFF0E0E11.toInt(), 8f)
        thumb.clipToOutline = true
        thumb.alpha = if (w.minimized) 0.6f else 1f
        card.addView(thumb, LinearLayout.LayoutParams(width, height))
        card.setOnClickListener { picked(w) }
        card.setOnHoverListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_HOVER_ENTER) {
                index = i
                highlight()
            }
            false
        }
        cards += card
        return card
    }

    private fun highlight() = cards.forEachIndexed { i, card -> card.background = style.round(if (i == index) style.selected else 0, 12f) }

    companion object {
        private const val GLASS = 0xE03B3D47.toInt()
        private const val PADDING = 14
    }
}

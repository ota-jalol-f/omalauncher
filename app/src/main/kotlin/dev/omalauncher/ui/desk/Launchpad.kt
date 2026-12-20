package dev.omalauncher.ui.desk

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.omalauncher.R
import dev.omalauncher.ui.desk.chrome.DeskStyle
import dev.omalauncher.ui.desk.chrome.Glyph
import dev.omalauncher.ui.desk.chrome.SharedIcon

@SuppressLint("ViewConstructor")
class Launchpad(
    private val screen: DeskScreen,
) : FrameLayout(screen.context) {
    private val style: DeskStyle = screen.style
    private val grid = GridLayout(context)
    private val query = StringBuilder()
    private val field: TextView
    private var all: List<DeskApp> = emptyList()
    private var shown: List<DeskApp> = emptyList()
    private var selected = 0

    init {
        elevation = style.dp(55).toFloat()
        setBackgroundColor(0xD80C0C10.toInt())
        setOnClickListener { screen.closeLaunchpad() }
        val column = LinearLayout(context)
        column.orientation = LinearLayout.VERTICAL
        column.gravity = Gravity.CENTER_HORIZONTAL
        val search = LinearLayout(context)
        search.gravity = Gravity.CENTER_VERTICAL
        search.background = style.round(0x26FFFFFF, 10f, style.line)
        search.setPadding(style.dp(12), 0, style.dp(12), 0)
        search.addView(ImageView(context).apply { setImageDrawable(Glyph(Glyph.Kind.SEARCH, style.textDim)) }, LinearLayout.LayoutParams(style.dp(18), style.dp(18)))
        field = style.text("", 15f, style.text)
        field.hint = context.getString(R.string.desk_search)
        field.setHintTextColor(style.textFaint)
        field.setPadding(style.dp(10), 0, 0, 0)
        search.addView(field, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        search.isClickable = true
        column.addView(search, LinearLayout.LayoutParams(style.dp(360), style.dp(38)).apply { topMargin = style.dp(56) })
        val scroll = ScrollView(context)
        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(grid)
        column.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, 0, 1f).apply { topMargin = style.dp(28) })
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun open() {
        all = screen.apps.all()
        query.clear()
        filter()
    }

    fun reload() {
        all = screen.apps.all()
        filter()
    }

    fun type(text: CharSequence) {
        for (ch in text) {
            if (ch == '\n') {
                launchSelected()
                return
            }
            if (!ch.isISOControl()) query.append(ch)
        }
        filter()
    }

    fun backspace() {
        if (query.isEmpty()) return
        query.setLength(query.length - 1)
        filter()
    }

    fun moveSelection(step: Int) {
        if (shown.isEmpty()) return
        selected = (selected + step).coerceIn(0, shown.size - 1)
        highlight()
    }

    fun launchSelected() {
        val app = shown.getOrNull(selected) ?: return
        screen.closeLaunchpad()
        screen.activate(app)
    }

    private fun filter() {
        field.text = query
        val q = query.toString().trim().lowercase()
        shown = if (q.isEmpty()) all else all.filter { it.label.lowercase().contains(q) }.sortedBy { if (it.label.lowercase().startsWith(q)) 0 else 1 }
        selected = 0
        render()
    }

    private fun render() {
        grid.removeAllViews()
        val cell = style.dp(112)
        val columns = ((screen.root.width - style.dp(160)) / cell).coerceIn(4, 9)
        grid.columnCount = columns
        for (app in shown) {
            val v = LinearLayout(context)
            v.orientation = LinearLayout.VERTICAL
            v.gravity = Gravity.CENTER_HORIZONTAL
            v.setPadding(style.dp(6), style.dp(10), style.dp(6), style.dp(8))
            v.addView(ImageView(context).apply { setImageDrawable(SharedIcon(app.icon)) }, LinearLayout.LayoutParams(style.dp(58), style.dp(58)))
            val name = style.text(app.label, 12f, style.text)
            name.gravity = Gravity.CENTER
            v.addView(name, LinearLayout.LayoutParams(cell - style.dp(16), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = style.dp(8) })
            if (app.kind == DeskApp.Kind.LINUX) {
                v.addView(style.text(context.getString(R.string.desk_linux_badge), 10f, style.textFaint).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(cell - style.dp(16), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = style.dp(2) })
            }
            style.hoverable(v, 12f)
            v.setOnClickListener {
                screen.closeLaunchpad()
                screen.activate(app)
            }
            grid.addView(v, GridLayout.LayoutParams().apply { width = cell })
        }
        highlight()
    }

    private fun highlight() {
        for (i in 0 until grid.childCount) {
            val v = grid.getChildAt(i)
            v.background = style.round(if (i == selected && query.isNotEmpty()) style.selected else 0, 12f)
        }
    }
}

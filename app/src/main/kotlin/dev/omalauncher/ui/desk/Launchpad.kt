package dev.omalauncher.ui.desk

import android.annotation.SuppressLint
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.omalauncher.R
import dev.omalauncher.ui.desk.chrome.DeskStyle
import dev.omalauncher.ui.desk.chrome.Glyph
import dev.omalauncher.ui.desk.chrome.SharedIcon
import dev.omalauncher.ui.desk.chrome.TypedField

@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Launchpad(
    private val screen: DeskScreen,
) : FrameLayout(screen.ui) {
    private val style: DeskStyle = screen.style
    private val groups = LinearLayout(context)
    private val cells = ArrayList<View>()
    private val query = StringBuilder()
    private val field: TypedField
    private var all: List<DeskApp> = emptyList()
    private var shown: List<DeskApp> = emptyList()
    private var selected = 0

    init {
        elevation = style.dp(55).toFloat()
        setBackgroundColor(0xD80C0C10.toInt())
        val column = LinearLayout(context)
        column.orientation = LinearLayout.VERTICAL
        column.gravity = Gravity.CENTER_HORIZONTAL
        val search = LinearLayout(context)
        search.gravity = Gravity.CENTER_VERTICAL
        search.background = style.round(0x26FFFFFF, 10f, style.line)
        search.setPadding(style.dp(12), 0, style.dp(12), 0)
        search.addView(ImageView(context).apply { setImageDrawable(Glyph(Glyph.Kind.SEARCH, style.textDim)) }, LinearLayout.LayoutParams(style.dp(18), style.dp(18)))
        field = TypedField(style, 15f, context.getString(R.string.desk_search)) { screen.host.activity?.askKeyboard() }
        field.setPadding(style.dp(10), 0, 0, 0)
        search.addView(field, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        search.setOnClickListener { screen.host.activity?.askKeyboard() }
        column.addView(search, LinearLayout.LayoutParams(style.dp(360), style.dp(38)).apply { topMargin = style.dp(56) })
        val scroll = ScrollView(context)
        scroll.isVerticalScrollBarEnabled = false
        groups.orientation = LinearLayout.VERTICAL
        scroll.addView(groups)
        column.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, 0, 1f).apply { topMargin = style.dp(28) })
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private var downX = 0f
    private var downY = 0f

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
            }
            MotionEvent.ACTION_UP -> if (Math.hypot((e.x - downX).toDouble(), (e.y - downY).toDouble()) < style.dp(STILL_DP)) screen.closeLaunchpad()
        }
        return true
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
        field.show(query)
        val q = query.toString().trim().lowercase()
        val found = if (q.isEmpty()) all else all.filter { it.label.lowercase().contains(q) }.sortedBy { if (it.label.lowercase().startsWith(q)) 0 else 1 }
        shown = found.filter { it.fromLinux } + found.filter { !it.fromLinux }
        selected = 0
        render()
    }

    private fun render() {
        groups.removeAllViews()
        cells.clear()
        group(R.string.desk_linux_badge, shown.filter { it.fromLinux })
        group(R.string.desk_apps_android, shown.filter { !it.fromLinux })
        highlight()
    }

    private fun group(
        title: Int,
        apps: List<DeskApp>,
    ) {
        if (apps.isEmpty()) return
        val cell = style.dp(112)
        val heading = style.text(context.getString(title), 15f, style.textDim, bold = true)
        groups.addView(heading, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(style.dp(14), if (groups.childCount == 0) 0 else style.dp(22), 0, style.dp(8)) })
        val grid = GridLayout(context)
        grid.columnCount = ((screen.root.width - style.dp(160)) / cell).coerceIn(4, 9)
        for (app in apps) {
            val v = LinearLayout(context)
            v.orientation = LinearLayout.VERTICAL
            v.gravity = Gravity.CENTER_HORIZONTAL
            v.setPadding(style.dp(6), style.dp(10), style.dp(6), style.dp(8))
            v.addView(ImageView(context).apply { setImageDrawable(SharedIcon(app.icon)) }, LinearLayout.LayoutParams(style.dp(58), style.dp(58)))
            val name = style.text(app.label, 12f, style.text)
            name.gravity = Gravity.CENTER
            v.addView(name, LinearLayout.LayoutParams(cell - style.dp(16), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = style.dp(8) })
            style.hoverable(v, 12f)
            v.setOnClickListener {
                screen.closeLaunchpad()
                screen.activate(app)
            }
            grid.addView(v, GridLayout.LayoutParams().apply { width = cell })
            cells += v
        }
        groups.addView(grid, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun highlight() {
        cells.forEachIndexed { i, v ->
            v.background = style.round(if (i == selected && query.isNotEmpty()) style.selected else 0, 12f)
        }
    }

    private companion object {
        const val STILL_DP = 8
    }
}

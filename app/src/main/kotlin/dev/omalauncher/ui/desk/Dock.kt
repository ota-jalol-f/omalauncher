package dev.omalauncher.ui.desk

import android.annotation.SuppressLint
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import dev.omalauncher.R
import dev.omalauncher.ui.desk.chrome.DeskStyle
import dev.omalauncher.ui.desk.chrome.Glyph
import dev.omalauncher.ui.desk.chrome.MenuItem
import dev.omalauncher.ui.desk.chrome.SharedIcon

@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Dock(
    private val screen: DeskScreen,
) : LinearLayout(screen.context) {
    private val style: DeskStyle = screen.style
    var shown = true
        private set
    val side get() = screen.prefs.dockSide
    val vertical get() = side != DeskPrefs.SIDE_BOTTOM
    private var iconSize = style.dp(46)

    private fun fittingIcon(items: Int): Int {
        val wanted = style.dp(46 * screen.prefs.dockSize / 100f)
        val room = (if (vertical) screen.root.height - screen.barHeight else screen.root.width) - style.dp(64)
        if (room <= 0) return wanted
        return minOf(wanted, room / items - style.dp(10)).coerceAtLeast(style.dp(20))
    }

    init {
        elevation = style.dp(40).toFloat()
        background = style.round(style.panel, 18f, style.line)
        gravity = Gravity.CENTER
    }

    fun layoutParamsFor(): FrameLayout.LayoutParams {
        val margin = style.dp(8)
        return when (side) {
            DeskPrefs.SIDE_LEFT -> FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = margin }
            DeskPrefs.SIDE_BOTTOM -> FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = margin }
            else -> FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = margin }
        }
    }

    private val pinnedViews = LinkedHashMap<String, View>()
    private var drag: Drag? = null
    private var stale = false

    private inner class Drag(
        private val view: View,
        private val key: String,
        private val from: Float,
    ) {
        private val others = pinnedViews.filterKeys { it != key }.values.toList()
        private val start = along(pinnedViews.values.firstOrNull() ?: view)
        private var index = -1

        init {
            view.isPressed = false
            view.elevation = style.dp(8).toFloat()
            screen.hideTip()
        }

        fun move(at: Float) {
            val shift = at - from
            if (vertical) view.translationY = shift else view.translationX = shift
            val extent = view.width
            val centre = along(view) + extent / 2 + shift
            val last = if (key in pinnedViews) others.size else others.size + 1
            val over = key in pinnedViews || centre < start + last * extent
            val next = if (over) ((centre - start) / extent).toInt().coerceIn(0, others.size) else -1
            if (next == index) return
            index = next
            others.forEachIndexed { i, v ->
                val slot = start + (if (next in 0..i) i + 1 else i) * extent
                val by = if (next < 0) 0f else slot - along(v)
                v.animate().setDuration(130).run { if (vertical) translationY(by) else translationX(by) }.start()
            }
        }

        fun drop() {
            if (index >= 0) screen.prefs.pinned = DeskLayout.reordered(screen.prefs.pinned, pinnedViews.keys.filter { it != key }, key, index)
            stale = true
        }

        private fun along(v: View) = (if (vertical) v.top else v.left).toFloat()
    }

    private fun draggable(
        view: View,
        key: String,
    ) {
        var down = 0f
        view.setOnTouchListener { v, e ->
            val at = if (vertical) e.rawY else e.rawX
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> down = at
                MotionEvent.ACTION_MOVE -> {
                    if (drag == null && Math.abs(at - down) > style.dp(5)) drag = Drag(v, key, down)
                    drag?.move(at)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val done = drag ?: return@setOnTouchListener false
                    if (e.actionMasked == MotionEvent.ACTION_UP) done.drop() else stale = true
                    drag = null
                    post { if (stale) rebuild() }
                    return@setOnTouchListener true
                }
            }
            drag != null
        }
    }

    fun rebuild() {
        if (drag != null) {
            stale = true
            return
        }
        stale = false
        pinnedViews.clear()
        removeAllViews()
        val pinnedKeys = screen.prefs.pinned.mapNotNull { screen.apps.find(it)?.key }.toSet()
        iconSize = fittingIcon(1 + pinnedKeys.size + screen.windows.map { it.content.appKey }.filter { it !in pinnedKeys }.distinct().size + screen.windows.count { it.minimized })
        orientation = if (vertical) VERTICAL else HORIZONTAL
        val pad = style.dp(7)
        setPadding(pad, pad, pad, pad)
        addView(item(launchpadIcon(), style.context.getString(R.string.desk_apps), running = false) { screen.toggleLaunchpad() })
        val pinned = screen.prefs.pinned
        val shownKeys = LinkedHashSet<String>()
        for (key in pinned) {
            val app = screen.apps.find(key) ?: continue
            shownKeys += app.key
            addView(appItem(app, pinned = true, place = key).also { pinnedViews[key] = it })
        }
        val running = screen.windows.filter { it.content.appKey !in shownKeys }.map { it.content.appKey }.distinct()
        if (running.isNotEmpty()) addView(separator())
        for (key in running) {
            val window = screen.windows.first { it.content.appKey == key }
            val app = screen.apps.find(key)
            if (app != null) {
                addView(appItem(app, pinned = false))
            } else {
                addView(item(window.content.icon ?: Glyph(Glyph.Kind.WINDOWS, style.text), window.title.text.toString(), running = true) { screen.activateKey(key) }.also { attachMenu(it, key, null, false) })
            }
        }
        val minimized = screen.windows.filter { it.minimized }
        if (minimized.isNotEmpty()) {
            addView(separator())
            for (w in minimized) {
                val box = FrameLayout(context)
                val thumb = w.snapshot
                val image =
                    ImageView(context).apply {
                        if (thumb != null) setImageBitmap(thumb) else setImageDrawable(w.content.icon?.let(::SharedIcon))
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        background = style.round(0xFF000000.toInt(), 6f, style.line)
                        clipToOutline = true
                    }
                box.addView(image, FrameLayout.LayoutParams(iconSize, (iconSize * 0.72f).toInt(), Gravity.CENTER))
                val badge = ImageView(context).apply { setImageDrawable(w.content.icon?.let(::SharedIcon)) }
                box.addView(badge, FrameLayout.LayoutParams(style.dp(20), style.dp(20), Gravity.BOTTOM or Gravity.END))
                box.contentDescription = w.title.text
                box.setOnClickListener { screen.focus(w) }
                box.setOnHoverListener { view, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_HOVER_ENTER -> screen.showTip(w.title.text.toString(), view, side)
                        MotionEvent.ACTION_HOVER_EXIT -> screen.hideTip()
                    }
                    false
                }
                addView(box, LayoutParams(iconSize + style.dp(10), iconSize + style.dp(6)))
            }
        }
    }

    private fun separator() =
        View(context).apply {
            setBackgroundColor(style.line)
            layoutParams =
                if (vertical) {
                    LayoutParams(iconSize - style.dp(8), maxOf(1, style.dp(1))).apply { setMargins(0, style.dp(6), 0, style.dp(6)) }
                } else {
                    LayoutParams(maxOf(1, style.dp(1)), iconSize - style.dp(8)).apply { setMargins(style.dp(6), 0, style.dp(6), 0) }
                }
        }

    private fun launchpadIcon() =
        android.graphics.drawable.LayerDrawable(arrayOf(style.round(0x33FFFFFF, 12f), Glyph(Glyph.Kind.GRID, style.text))).apply {
            val inset = style.dp(10)
            setLayerInset(1, inset, inset, inset, inset)
        }

    private fun appItem(
        app: DeskApp,
        pinned: Boolean,
        place: String = app.key,
    ): View {
        val running = screen.windows.any { it.content.appKey == app.key }
        val v = item(app.icon, app.label, running) { screen.activate(app) }
        attachMenu(v, app.key, app, pinned)
        draggable(v, place)
        return v
    }

    private fun attachMenu(
        v: View,
        key: String,
        app: DeskApp?,
        pinned: Boolean,
    ) {
        v.setOnGenericMotionListener { view, e ->
            if (e.actionMasked == MotionEvent.ACTION_BUTTON_PRESS && e.actionButton == MotionEvent.BUTTON_SECONDARY) {
                menuFor(view, key, app, pinned)
                true
            } else {
                false
            }
        }
        v.tag = Runnable { menuFor(v, key, app, pinned) }
    }

    fun menuFor(
        v: View,
        key: String,
        app: DeskApp?,
        pinned: Boolean,
    ) {
        val c = style.context
        val windows = screen.windows.filter { it.content.appKey == key }
        val items =
            buildList {
                if (app != null) add(MenuItem(c.getString(R.string.desk_new_window)) { screen.launch(app) })
                for (w in windows) add(MenuItem(w.title.text.toString(), separatorBefore = size > 0 && w === windows.first()) { screen.focus(w) })
                if (app != null) {
                    add(
                        MenuItem(c.getString(if (pinned) R.string.desk_unpin else R.string.desk_pin), separatorBefore = true) {
                            screen.prefs.pinned = if (pinned) screen.prefs.pinned - key else screen.prefs.pinned + key
                            rebuild()
                        },
                    )
                }
                if (windows.isNotEmpty()) add(MenuItem(c.getString(R.string.desk_close_all)) { windows.forEach { it.close() } })
            }
        val at = IntArray(2)
        v.getLocationInWindow(at)
        screen.showMenu(items, Rect(at[0], at[1], at[0] + v.width, at[1] + v.height), below = side != DeskPrefs.SIDE_BOTTOM)
    }

    private fun item(
        icon: android.graphics.drawable.Drawable,
        label: String,
        running: Boolean,
        click: () -> Unit,
    ): View {
        val box = FrameLayout(context)
        val image = ImageView(context).apply { setImageDrawable(SharedIcon(icon)) }
        box.addView(image, FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER))
        if (running) {
            val dot = View(context).apply { background = style.round(style.text, 3f) }
            val d = style.dp(4)
            val lp =
                when (side) {
                    DeskPrefs.SIDE_BOTTOM -> FrameLayout.LayoutParams(d, d, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
                    DeskPrefs.SIDE_LEFT -> FrameLayout.LayoutParams(d, d, Gravity.START or Gravity.CENTER_VERTICAL)
                    else -> FrameLayout.LayoutParams(d, d, Gravity.END or Gravity.CENTER_VERTICAL)
                }
            box.addView(dot, lp)
        }
        box.contentDescription = label
        box.setOnClickListener { click() }
        box.setOnHoverListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER -> {
                    image.animate().scaleX(1.14f).scaleY(1.14f).setDuration(110).start()
                    screen.showTip(label, view, side)
                }
                MotionEvent.ACTION_HOVER_EXIT -> {
                    image.animate().scaleX(1f).scaleY(1f).setDuration(140).start()
                    screen.hideTip()
                }
            }
            false
        }
        val extent = iconSize + style.dp(10)
        box.layoutParams = if (vertical) LayoutParams(extent, extent) else LayoutParams(extent, extent)
        return box
    }

    fun reveal(show: Boolean) {
        if (shown == show || drag != null) return
        shown = show
        val distance = (if (vertical) width else height) + style.dp(16)
        val tx =
            when {
                show -> 0f
                side == DeskPrefs.SIDE_RIGHT -> distance.toFloat()
                side == DeskPrefs.SIDE_LEFT -> -distance.toFloat()
                else -> 0f
            }
        val ty = if (!show && side == DeskPrefs.SIDE_BOTTOM) distance.toFloat() else 0f
        animate().translationX(tx).translationY(ty).setDuration(if (show) 160 else 220).setInterpolator(DecelerateInterpolator()).start()
    }

    fun hideNow() {
        shown = false
        val distance = (if (vertical) width else height) + style.dp(16)
        translationX = if (side == DeskPrefs.SIDE_RIGHT) distance.toFloat() else if (side == DeskPrefs.SIDE_LEFT) -distance.toFloat() else 0f
        translationY = if (side == DeskPrefs.SIDE_BOTTOM) distance.toFloat() else 0f
    }

    fun showNow() {
        shown = true
        translationX = 0f
        translationY = 0f
    }

    fun extent() = if (vertical) width + style.dp(8) else height + style.dp(8)

    fun near(
        x: Float,
        y: Float,
        w: Int,
        h: Int,
    ): Boolean {
        val edge = style.dp(3)
        return when (side) {
            DeskPrefs.SIDE_RIGHT -> x >= w - edge
            DeskPrefs.SIDE_LEFT -> x <= edge
            else -> y >= h - edge
        }
    }

    fun away(
        x: Float,
        y: Float,
        w: Int,
        h: Int,
    ): Boolean {
        val keep = extent() + style.dp(48)
        return when (side) {
            DeskPrefs.SIDE_RIGHT -> x < w - keep
            DeskPrefs.SIDE_LEFT -> x > keep
            else -> y < h - keep
        }
    }
}

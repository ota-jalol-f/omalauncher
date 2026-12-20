package dev.omalauncher.ui.desk

import android.annotation.SuppressLint
import android.text.format.DateUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.omalauncher.R
import dev.omalauncher.system.Note
import dev.omalauncher.system.NotificationFeed
import dev.omalauncher.ui.desk.chrome.DeskStyle
import dev.omalauncher.ui.desk.chrome.Glyph

@SuppressLint("ViewConstructor")
class NoteCards(
    private val screen: DeskScreen,
) : LinearLayout(screen.context),
    NotificationFeed.Listener {
    private val style: DeskStyle = screen.style
    private val shown = LinkedHashMap<String, View>()
    private var center: FrameLayout? = null

    init {
        orientation = VERTICAL
        clipChildren = false
        elevation = style.dp(75).toFloat()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        NotificationFeed.listen(this)
    }

    override fun onDetachedFromWindow() {
        NotificationFeed.forget(this)
        super.onDetachedFromWindow()
    }

    override fun arrived(note: Note) {
        post {
            shown.remove(note.key)?.let(::removeView)
            if (screen.quiet) return@post refreshCenter()
            val card = card(note, inCenter = false)
            shown[note.key] = card
            addView(card, 0, LayoutParams(style.dp(WIDTH), LayoutParams.WRAP_CONTENT).apply { bottomMargin = style.dp(8) })
            card.translationX = style.dp(WIDTH + 20).toFloat()
            card.animate().translationX(0f).setDuration(220).start()
            while (childCount > MOST) shown.remove(shown.keys.first())?.let(::removeView)
            if (!note.urgent) postDelayed({ hide(note.key) }, SHOWN_MS)
            refreshCenter()
        }
    }

    override fun changed() {
        post {
            val live = NotificationFeed.all.map { it.key }.toSet()
            shown.keys.filter { it !in live }.forEach(::hide)
            refreshCenter()
        }
    }

    private fun hide(key: String) {
        val card = shown.remove(key) ?: return
        card.animate().translationX(style.dp(WIDTH + 20).toFloat()).alpha(0f).setDuration(180).withEndAction { removeView(card) }.start()
    }

    private fun card(
        note: Note,
        inCenter: Boolean,
    ): View {
        val box = LinearLayout(context)
        box.orientation = VERTICAL
        box.background = style.round(style.panel, 14f, style.line)
        box.elevation = if (inCenter) 0f else style.dp(12).toFloat()
        box.setPadding(style.dp(12), style.dp(10), style.dp(12), style.dp(10))
        val head = LinearLayout(context)
        head.gravity = Gravity.CENTER_VERTICAL
        val icon = ImageView(context).apply { setImageDrawable(note.icon ?: Glyph(Glyph.Kind.WINDOWS, style.text)) }
        head.addView(icon, LayoutParams(style.dp(28), style.dp(28)).apply { rightMargin = style.dp(10) })
        val words = LinearLayout(context)
        words.orientation = VERTICAL
        val top = LinearLayout(context)
        top.addView(style.text(note.app, 11.5f, style.textDim), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        top.addView(style.text(age(note.time), 11f, style.textDim))
        words.addView(top)
        words.addView(style.text(note.title, 13f, style.text, bold = true).apply { setPadding(0, style.dp(2), 0, 0) })
        if (note.text.isNotBlank()) {
            words.addView(
                style.text(note.text, 12.5f, style.text).apply {
                    isSingleLine = false
                    maxLines = if (inCenter) 6 else 3
                    setPadding(0, style.dp(2), 0, 0)
                },
            )
        }
        head.addView(words, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        box.addView(head)
        val close =
            ImageView(context).apply {
                setImageDrawable(Glyph(Glyph.Kind.CLOSE, style.text))
                background = style.round(style.chrome, 10f, style.line)
                visibility = View.INVISIBLE
                setOnClickListener {
                    note.dismiss()
                    hide(note.key)
                }
            }
        val buttons = LinearLayout(context)
        buttons.visibility = View.GONE
        for ((label, act) in note.actions) {
            val b = style.text(label, 12f, style.text, bold = true)
            b.gravity = Gravity.CENTER
            b.background = style.round(style.chrome, 8f, style.line)
            style.hoverable(b, 8f, style.chrome)
            b.setOnClickListener {
                act()
                hide(note.key)
            }
            buttons.addView(b, LayoutParams(0, style.dp(28), 1f).apply { setMargins(style.dp(3), style.dp(8), style.dp(3), 0) })
        }
        if (note.actions.isNotEmpty()) box.addView(buttons)
        box.setOnClickListener {
            note.open?.invoke()
            hide(note.key)
            if (inCenter) closeCenter()
        }
        box.setOnHoverListener { _, e ->
            val inside = e.actionMasked != MotionEvent.ACTION_HOVER_EXIT
            close.visibility = if (inside) View.VISIBLE else View.INVISIBLE
            if (note.actions.isNotEmpty()) buttons.visibility = if (inside) View.VISIBLE else View.GONE
            false
        }
        val frame = FrameLayout(context)
        frame.clipChildren = false
        frame.addView(box, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        frame.addView(close, FrameLayout.LayoutParams(style.dp(20), style.dp(20)).apply { setMargins(-style.dp(6), -style.dp(6), 0, 0) })
        frame.setOnHoverListener { _, e ->
            box.dispatchGenericMotionEvent(e)
            false
        }
        return frame
    }

    fun toggleCenter() {
        if (center != null) return closeCenter()
        val shade = FrameLayout(context)
        shade.setOnClickListener { closeCenter() }
        shade.elevation = style.dp(74).toFloat()
        center = shade
        screen.root.addView(shade, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        refreshCenter()
    }

    fun closeCenter() {
        center?.let(screen.root::removeView)
        center = null
    }

    private fun refreshCenter() {
        val shade = center ?: return
        shade.removeAllViews()
        val list = LinearLayout(context)
        list.orientation = VERTICAL
        val notes = NotificationFeed.all
        val head = LinearLayout(context)
        head.gravity = Gravity.CENTER_VERTICAL
        head.addView(style.text(context.getString(R.string.desk_notifications), 14f, style.text, bold = true), LayoutParams(0, style.dp(30), 1f))
        if (notes.isNotEmpty()) {
            val clear = style.text(context.getString(R.string.desk_notifications_clear), 12f, style.textDim)
            clear.setPadding(style.dp(8), 0, style.dp(8), 0)
            style.hoverable(clear, 6f)
            clear.setOnClickListener { NotificationFeed.clear() }
            head.addView(clear, LayoutParams(LayoutParams.WRAP_CONTENT, style.dp(24)))
        }
        list.addView(head)
        if (notes.isEmpty()) list.addView(style.text(context.getString(R.string.desk_notifications_none), 13f, style.textDim).apply { setPadding(0, style.dp(16), 0, style.dp(16)) })
        for (n in notes) list.addView(card(n, inCenter = true), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = style.dp(8) })
        val scroll = ScrollView(context)
        scroll.isVerticalScrollBarEnabled = false
        scroll.addView(list)
        scroll.setPadding(style.dp(12), style.dp(10), style.dp(12), style.dp(10))
        scroll.background = style.round(style.panel, 16f, style.line)
        scroll.isClickable = true
        shade.addView(scroll, FrameLayout.LayoutParams(style.dp(WIDTH + 24), FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { setMargins(0, screen.barHeight + style.dp(6), style.dp(10), style.dp(10)) })
    }

    companion object {
        private const val WIDTH = 340
        private const val MOST = 4
        private const val SHOWN_MS = 6000L
    }

    private fun age(time: Long): CharSequence {
        val now = System.currentTimeMillis()
        return if (now - time < DateUtils.MINUTE_IN_MILLIS) context.getString(R.string.desk_notifications_now) else DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS)
    }
}

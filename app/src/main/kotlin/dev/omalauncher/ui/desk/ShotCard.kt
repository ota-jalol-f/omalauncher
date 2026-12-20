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
import dev.omalauncher.ui.desk.chrome.Glyph

@SuppressLint("ViewConstructor")
class ShotCard(
    private val screen: DeskScreen,
    private val shot: Shot,
) : LinearLayout(screen.context) {
    private val style: DeskStyle = screen.style
    private val leave = Runnable { screen.closeShot(this) }

    init {
        orientation = VERTICAL
        elevation = style.dp(44).toFloat()
        background = style.round(style.panelSolid, 12f)
        setPadding(style.dp(6), style.dp(6), style.dp(6), style.dp(4))
        val picture = ImageView(context)
        picture.setImageBitmap(shot.picture)
        picture.scaleType = ImageView.ScaleType.FIT_CENTER
        val width = style.dp(WIDTH)
        val height = (width * shot.picture.height / shot.picture.width).coerceIn(style.dp(40), style.dp(TALLEST))
        picture.setOnClickListener { act { screen.host.screenshots.open(screen, shot) } }
        addView(picture, LayoutParams(width, height))
        val actions = LinearLayout(context)
        actions.gravity = Gravity.CENTER
        actions.addView(action(Glyph.Kind.SHARE, R.string.desk_shot_share) { act { screen.host.screenshots.share(screen, shot) } })
        actions.addView(
            action(Glyph.Kind.COPY, R.string.desk_shot_copy) {
                screen.host.screenshots.copy(shot.uri)
                act { }
            },
        )
        actions.addView(action(Glyph.Kind.TRASH, R.string.desk_shot_delete) { act { screen.host.screenshots.delete(shot) } })
        addView(actions, LayoutParams(LayoutParams.MATCH_PARENT, style.dp(34)))
        alpha = 0f
        translationX = style.dp(40).toFloat()
        animate().alpha(1f).translationX(0f).setDuration(180).start()
        postDelayed(leave, STAYS_MS)
    }

    private fun act(then: () -> Unit) {
        screen.closeShot(this)
        then()
    }

    private fun action(
        glyph: Glyph.Kind,
        label: Int,
        click: () -> Unit,
    ): View {
        val v = FrameLayout(context)
        v.addView(ImageView(context).apply { setImageDrawable(Glyph(glyph, style.text)) }, FrameLayout.LayoutParams(style.dp(18), style.dp(18), Gravity.CENTER))
        v.contentDescription = context.getString(label)
        style.hoverable(v, 8f)
        v.setOnClickListener { click() }
        v.layoutParams = LayoutParams(style.dp(52), style.dp(30))
        return v
    }

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        removeCallbacks(leave)
        if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) postDelayed(leave, STAYS_MS)
        return super.dispatchHoverEvent(event)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(leave)
        super.onDetachedFromWindow()
    }

    private companion object {
        const val WIDTH = 220
        const val TALLEST = 180
        const val STAYS_MS = 6000L
    }
}

package dev.omalauncher.ui.desk

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.view.KeyEvent
import android.view.View

interface DeskContent {
    val view: View
    val appKey: String
    val icon: Drawable?
    val title: String
    val scalable: Boolean get() = false
    val portrait: Boolean get() = false

    fun attached(window: DeskWindow) = Unit

    fun raised() = Unit

    fun shaped(window: DeskWindow) = Unit

    fun resizing(active: Boolean) = Unit

    fun hidden(gone: Boolean) = Unit

    fun focusChanged(focused: Boolean) = Unit

    fun key(event: KeyEvent): Boolean = false

    fun text(value: CharSequence): Boolean = false

    fun back(): Boolean = false

    val typesByItself: Boolean get() = false

    fun takeFocus() = Unit

    fun pressField() = Unit

    fun setScale(percent: Int) = Unit

    fun snapshot(done: (Bitmap?) -> Unit) {
        val v = view
        if (v.width < 2 || v.height < 2) return done(null)
        val scale = minOf(1f, AndroidContent.SNAPSHOT_WIDTH / v.width)
        val bitmap = Bitmap.createBitmap((v.width * scale).toInt().coerceAtLeast(1), (v.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        bitmap.setHasMipMap(true)
        val canvas = android.graphics.Canvas(bitmap)
        canvas.scale(scale, scale)
        v.draw(canvas)
        done(bitmap)
    }

    fun restyled(): DeskContent = this

    fun closed() = Unit

    fun park(): ((DeskScreen) -> DeskContent?)? = null
}

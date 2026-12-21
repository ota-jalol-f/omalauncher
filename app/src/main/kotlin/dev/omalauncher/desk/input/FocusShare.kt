package dev.omalauncher.desk.input

import android.graphics.PixelFormat
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.window.OnBackInvokedDispatcher
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class FocusShare(
    private val activity: ComponentActivity,
    private val key: (KeyEvent) -> Boolean,
    private val back: () -> Unit,
) {
    private var keys: KeyWindow? = null

    private var passed = false

    fun pass(on: Boolean) {
        if (passed == on) return
        passed = on
        val window = activity.window
        if (on) {
            window.addFlags(UNFOCUSED)
            window.decorView.post { if (passed) addKeys() }
        } else {
            window.clearFlags(UNFOCUSED)
            removeKeys()
        }
    }

    private fun addKeys() {
        if (keys != null || activity.isFinishing) return
        val params = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_PANEL, WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSPARENT)
        params.gravity = Gravity.TOP or Gravity.START
        params.token = activity.window.decorView.windowToken ?: return
        params.title = "desk-keys"
        val view = KeyWindow()
        if (runCatching { activity.windowManager.addView(view, params) }.isFailure) return
        keys = view
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            view.findOnBackInvokedDispatcher()?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { view.goBack() }
        }
    }

    private fun removeKeys() {
        keys?.let { runCatching { activity.windowManager.removeViewImmediate(it) } }
        keys = null
    }

    private inner class KeyWindow : View(activity) {
        private var keyboard = false
        private var keyboardClosedAt = 0L

        init {
            isFocusable = true
            isFocusableInTouchMode = true
            ViewCompat.setOnApplyWindowInsetsListener(this) { _, insets ->
                val shown = insets.isVisible(WindowInsetsCompat.Type.ime())
                if (keyboard && !shown) keyboardClosedAt = SystemClock.uptimeMillis()
                keyboard = shown
                insets
            }
        }

        fun goBack() {
            if (SystemClock.uptimeMillis() - keyboardClosedAt >= CLOSING_MS) back()
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode != KeyEvent.KEYCODE_BACK) return key(event) || super.dispatchKeyEvent(event)
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) goBack()
            return true
        }
    }

    private companion object {
        const val UNFOCUSED = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
        const val CLOSING_MS = 500L
    }
}

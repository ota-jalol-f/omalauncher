package dev.omalauncher.ui.desk

import android.annotation.SuppressLint
import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText

@SuppressLint("AppCompatCustomView")
class TypingField(
    context: Context,
) : EditText(context) {
    var clearing = false
        private set

    var typed: CharSequence = ""
        private set

    fun handOver(text: CharSequence) {
        typed = text.toString()
        clearing = true
        editableText.clear()
        clearing = false
    }

    override fun sendAccessibilityEventUnchecked(event: AccessibilityEvent) {
        if (clearing && event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) return
        if (clearing && event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED) return
        super.sendAccessibilityEventUnchecked(event)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (length() > 0) return
        info.text = typed
        info.setTextSelection(typed.length, typed.length)
    }
}

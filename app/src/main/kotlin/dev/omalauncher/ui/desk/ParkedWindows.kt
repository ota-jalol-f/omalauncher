package dev.omalauncher.ui.desk

import android.graphics.Rect

class ParkedWindow(
    val bounds: Rect,
    val restore: Rect?,
    val minimized: Boolean,
    val fullscreen: Boolean,
    val scalePercent: Int,
    val again: (DeskScreen) -> DeskContent?,
)

class ParkedWindows(
    val area: Rect,
    val windows: List<ParkedWindow>,
)

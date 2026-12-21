package dev.omalauncher.ui.assistant

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

private fun line(
    name: String,
    vararg paths: String,
): ImageVector =
    ImageVector
        .Builder(name, 24.dp, 24.dp, 24f, 24f)
        .apply {
            for (p in paths) {
                addPath(
                    PathParser().parsePathString(p).toNodes(),
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.8f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()

object Lines {
    val Menu by lazy { line("menu", "M4,7h16", "M4,12h16", "M4,17h10") }
    val Wave by lazy { line("wave", "M4,10v4", "M8,7v10", "M12,4v16", "M16,7v10", "M20,10v4") }
    val Agent by lazy { line("agent", "M4,5h16v14H4z", "M8,10l3,2 -3,2", "M13,15h4") }
    val Plus by lazy { line("plus", "M12,5v14", "M5,12h14") }
    val Mic by lazy { line("mic", "M12,3a3,3 0 0 1 3,3v6a3,3 0 0 1 -6,0V6a3,3 0 0 1 3,-3z", "M5.5,11a6.5,6.5 0 0 0 13,0", "M12,17.5V21") }
    val Send by lazy { line("send", "M12,19V5", "M6,11l6,-6 6,6") }
    val Stop by lazy { line("stop", "M7,7h10v10H7z") }
    val Close by lazy { line("close", "M6,6l12,12", "M18,6L6,18") }
    val Camera by lazy { line("camera", "M4,8h3l2,-3h6l2,3h3v11H4z", "M12,10a3.5,3.5 0 1 0 0,7a3.5,3.5 0 1 0 0,-7z") }
    val Photo by lazy { line("photo", "M4,5h16v14H4z", "M4,16l5,-5 4,4 3,-3 4,4", "M15.5,8.5h0.01") }
    val File by lazy { line("file", "M6,3h8l4,4v14H6z", "M14,3v4h4") }
    val Shield by lazy { line("shield", "M12,3l7,3v6c0,4.5 -3,7.5 -7,9c-4,-1.5 -7,-4.5 -7,-9V6z") }
    val Spark by lazy { line("spark", "M12,3l1.8,5.2L19,10l-5.2,1.8L12,17l-1.8,-5.2L5,10l5.2,-1.8z", "M18,16l0.8,2.2L21,19l-2.2,0.8L18,22l-0.8,-2.2L15,19l2.2,-0.8z") }
    val Bolt by lazy { line("bolt", "M13,3L5,14h6l-1,7 8,-11h-6z") }
    val Search by lazy { line("search", "M11,4a7,7 0 1 0 0,14a7,7 0 1 0 0,-14z", "M16,16l4.5,4.5") }
    val Trash by lazy { line("trash", "M4,7h16", "M9,7V4h6v3", "M6,7l1,13h10l1,-13") }
    val Pin by lazy { line("pin", "M9,4h6l-1,6 3,3H7l3,-3z", "M12,13v7") }
    val Edit by lazy { line("edit", "M4,20h4L19,9l-4,-4L4,16z", "M13.5,6.5l4,4") }
    val Restart by lazy { line("restart", "M4,12a8,8 0 1 0 2.4,-5.7", "M4,4v4h4") }
    val Dots by lazy { line("dots", "M6,12h0.01", "M12,12h0.01", "M18,12h0.01") }
    val Up by lazy { line("up", "M6,15l6,-6 6,6") }
    val Down by lazy { line("down", "M6,9l6,6 6,-6") }
    val Check by lazy { line("check", "M5,12.5l4.5,4.5L19,7") }
    val NewChat by lazy { line("new", "M4,20h4L19,9l-4,-4L4,16z", "M13.5,6.5l4,4", "M15,20h5") }
    val Gear by lazy { line("gear", "M12,9a3,3 0 1 0 0,6a3,3 0 1 0 0,-6z", "M12,2v3", "M12,19v3", "M2,12h3", "M19,12h3", "M4.9,4.9l2.1,2.1", "M17,17l2.1,2.1", "M4.9,19.1L7,17", "M17,7l2.1,-2.1") }
}

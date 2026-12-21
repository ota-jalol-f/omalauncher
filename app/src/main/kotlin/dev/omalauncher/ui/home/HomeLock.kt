package dev.omalauncher.ui.home

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.omalauncher.theme.LauncherStyle
import dev.omalauncher.theme.Palette
import dev.omalauncher.ui.frame
import dev.omalauncher.widgets.render.LongPressClaim
import kotlin.math.roundToInt

internal suspend fun AwaitPointerEventScope.holdStill(
    downId: PointerId,
    start: Offset,
    until: Long,
): Boolean {
    if (currentEvent.changes.firstOrNull { it.id == downId }?.pressed != true) return false
    return withTimeoutOrNull((until - SystemClock.uptimeMillis()).coerceAtLeast(0)) {
        while (true) {
            val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == downId } ?: return@withTimeoutOrNull
            c.consume()
            if (!c.pressed || (c.position - start).getDistance() > viewConfiguration.touchSlop) return@withTimeoutOrNull
        }
    } == null
}

internal suspend fun AwaitPointerEventScope.awaitHomeUnlock(
    downId: PointerId,
    start: Offset,
    since: Long,
    hint: (Offset?) -> Unit,
    unlock: () -> Unit,
): Boolean {
    if (!holdStill(downId, start, since + UNLOCK_HINT_MS)) return false
    hint(start)
    try {
        if (!holdStill(downId, start, since + UNLOCK_MS)) return false
    } finally {
        hint(null)
    }
    unlock()
    return true
}

internal suspend fun AwaitPointerEventScope.claimedBy(
    claims: LongPressClaim,
    downId: PointerId,
): Boolean {
    val held = SystemClock.uptimeMillis()
    withTimeoutOrNull(CLAIM_MS) {
        while (true) {
            val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == downId } ?: break
            if (!c.pressed) {
                c.consume()
                break
            }
        }
    }
    return claims.at >= held - viewConfiguration.longPressTimeoutMillis
}

@Composable
internal fun UnlockHint(at: Offset) {
    val shown = remember { Animatable(0f) }
    LaunchedEffect(Unit) { shown.animateTo(1f, tween(150)) }
    val density = LocalDensity.current
    val size = 36.dp
    val lift = with(density) { 64.dp.toPx() }
    val half = with(density) { size.toPx() / 2 }
    val lock = Palette.accent
    Box(
        Modifier
            .offset { IntOffset((at.x - half).roundToInt(), (at.y - lift - half).roundToInt()) }
            .size(size)
            .zIndex(6f)
            .graphicsLayer {
                alpha = shown.value
                scaleX = 0.8f + 0.2f * shown.value
                scaleY = 0.8f + 0.2f * shown.value
            }.frame(LauncherStyle.borderWidth, LauncherStyle.tileBorder, Palette.glass, radius = 12.dp),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = this.size.width
            val stroke = w * 0.07f
            val bodyW = w * 0.42f
            val bodyH = w * 0.32f
            val left = (w - bodyW) / 2
            val top = w * 0.48f
            drawArc(
                lock,
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = Offset(left + bodyW * 0.18f, top - bodyW * 0.42f),
                size = Size(bodyW * 0.64f, bodyW * 0.84f),
                style = Stroke(stroke),
            )
            drawRoundRect(lock, Offset(left, top), Size(bodyW, bodyH), CornerRadius(stroke))
        }
    }
}

private const val CLAIM_MS = 100L

private const val UNLOCK_HINT_MS = 1500L

private const val UNLOCK_MS = 3000L

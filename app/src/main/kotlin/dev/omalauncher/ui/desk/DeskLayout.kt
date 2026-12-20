package dev.omalauncher.ui.desk

import android.graphics.Rect

object DeskLayout {
    class Flow(
        val height: Int,
        val widths: List<Int>,
        val rows: List<IntRange>,
    )

    fun flow(
        aspects: List<Float>,
        maxWidth: Int,
        maxHeight: Int,
        tallest: Int,
        shortest: Int,
        gap: Int,
        extra: Int,
    ): Flow {
        var height = tallest
        while (true) {
            val widths = aspects.map { (height * it).toInt().coerceIn(minOf(height * 3 / 4, maxWidth), maxWidth) }
            val rows = ArrayList<IntRange>()
            var start = 0
            var used = 0
            for ((i, w) in widths.withIndex()) {
                val next = if (i == start) w else used + gap + w
                if (i > start && next > maxWidth) {
                    rows += start until i
                    start = i
                    used = w
                } else {
                    used = next
                }
            }
            if (widths.isNotEmpty()) rows += start until widths.size
            if (height <= shortest || rows.size * (height + extra) + (rows.size - 1) * gap <= maxHeight) return Flow(height, widths, rows)
            height = maxOf(shortest, height - 4)
        }
    }

    fun reordered(
        all: List<String>,
        shownOthers: List<String>,
        key: String,
        index: Int,
    ): List<String> {
        val rest = all - key
        val before = shownOthers.getOrNull(index)
        val at = if (before != null) rest.indexOf(before) else shownOthers.lastOrNull()?.let { rest.indexOf(it) + 1 } ?: rest.size
        return rest.take(at) + key + rest.drop(at)
    }

    fun moved(
        at: Int,
        fromStart: Int,
        fromEnd: Int,
        toStart: Int,
        toEnd: Int,
    ) = toStart + Math.round((at - fromStart).toFloat() * (toEnd - toStart) / maxOf(1, fromEnd - fromStart))

    fun moved(
        r: Rect,
        from: Rect,
        to: Rect,
    ) = Rect(
        moved(r.left, from.left, from.right, to.left, to.right),
        moved(r.top, from.top, from.bottom, to.top, to.bottom),
        moved(r.right, from.left, from.right, to.left, to.right),
        moved(r.bottom, from.top, from.bottom, to.top, to.bottom),
    )

    fun resize(
        start: Rect,
        edge: Int,
        dx: Int,
        dy: Int,
        minWidth: Int,
        minHeight: Int,
        bounds: Rect,
    ): Rect {
        var l = start.left
        var t = start.top
        var r = start.right
        var b = start.bottom
        if (edge and DeskWindow.LEFT != 0) l = minOf(start.left + dx, r - minWidth)
        if (edge and DeskWindow.RIGHT != 0) r = maxOf(start.right + dx, l + minWidth)
        if (edge and DeskWindow.TOP != 0) t = maxOf(bounds.top, minOf(start.top + dy, b - minHeight))
        if (edge and DeskWindow.BOTTOM != 0) b = maxOf(start.bottom + dy, t + minHeight)
        return Rect(l, t, r, b)
    }

    fun snapZone(
        x: Float,
        y: Float,
        width: Int,
        work: Rect,
        reach: Int,
    ): Rect? =
        when {
            y <= work.top + reach -> Rect(work)
            x <= reach -> Rect(work.left, work.top, work.centerX(), work.bottom)
            x >= width - 1 - reach -> Rect(work.centerX(), work.top, work.right, work.bottom)
            else -> null
        }

    fun cascade(
        index: Int,
        work: Rect,
        width: Int,
        height: Int,
        step: Int,
    ): Rect {
        val w = minOf(width, work.width())
        val h = minOf(height, work.height())
        val room = maxOf(1, minOf((work.width() - w) / step, (work.height() - h) / step))
        val n = index % (room + 1)
        val left = work.left + (work.width() - w) / 2 - room * step / 2 + n * step
        val top = work.top + maxOf(0, (work.height() - h) / 2 - room * step / 2) + n * step
        return Rect(left.coerceIn(work.left, work.right - w), top.coerceIn(work.top, work.bottom - h), 0, 0).let { Rect(it.left, it.top, it.left + w, it.top + h) }
    }
}

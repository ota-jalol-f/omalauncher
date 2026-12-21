package dev.omalauncher.widgets

import kotlin.math.abs

internal fun reorderCells(
    cells: Map<String, Cell>,
    target: Cell,
    cols: Int,
    rows: Int,
    before: Boolean = false,
    step: (String) -> Int = { 1 },
): Map<String, Cell>? {
    fun fits(c: Cell) = c.x >= 0 && c.y >= 0 && c.w > 0 && c.h > 0 && c.right <= cols && c.bottom <= rows
    if (!fits(target) || cells.values.any { !fits(it) }) return null
    if (cells.values.sumOf { it.w * it.h } + target.w * target.h > cols * rows) return null
    var attempts = 2000

    fun move(key: String, plan: Map<String, Cell>, locked: Set<String>): Map<String, Cell>? {
        if (--attempts < 0) return null
        val original = cells.getValue(key)
        val step = step(key)
        for (candidate in nearestCells(original, cols, rows, before, step)) {
            if (--attempts < 0) return null
            if (candidate.overlaps(target)) continue
            val collisions = plan.filter { (other, c) -> other != key && c.overlaps(candidate) }.keys
            if (collisions.any { it in locked }) continue
            var next: Map<String, Cell>? = plan + (key to candidate)
            for (other in collisions) {
                next = move(other, next ?: break, locked + key)
                if (next == null) break
            }
            if (next != null) return next
        }
        return null
    }

    var plan = cells
    for (key in cells.keys.sortedBy { cells.getValue(it).y * cols + cells.getValue(it).x }) {
        if (plan.getValue(key).overlaps(target)) plan = move(key, plan, emptySet()) ?: return null
    }
    if (plan.any { (key, cell) -> plan.any { (other, c) -> other != key && c.overlaps(cell) } }) return null
    return plan
}

internal fun nearestCells(
    original: Cell,
    cols: Int,
    rows: Int,
    before: Boolean,
    step: Int,
): Sequence<Cell> =
    sequence {
        val maxX = cols - original.w
        val maxY = rows - original.h
        val start = original.y * cols + original.x
        val farthest = maxOf(original.x, maxX - original.x) + maxOf(original.y, maxY - original.y)
        for (side in listOf(before, !before)) {
            val top = if (side) 0 else original.y
            val bottom = if (side) original.y else maxY
            for (d in 0..farthest) {
                val from = maxOf(top, original.y - d)
                var y = (from + step - 1) / step * step
                while (y <= minOf(bottom, original.y + d)) {
                    val r = d - abs(y - original.y)
                    for (x in if (r == 0) intArrayOf(original.x) else intArrayOf(original.x - r, original.x + r)) {
                        if (x < 0 || x > maxX || x % step != 0 || (y * cols + x < start) != side) continue
                        yield(original.copy(x = x, y = y))
                    }
                    y += step
                }
            }
        }
    }

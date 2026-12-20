package dev.omalauncher.desk.input

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

interface PadOutput {
    fun move(
        dx: Float,
        dy: Float,
    )

    fun button(
        button: Int,
        down: Boolean,
    )

    fun scroll(
        horizontal: Float,
        vertical: Float,
    )

    fun gesture(gesture: PadGesture)
}

enum class PadGesture { DOUBLE_TAP, TAP3, SWITCH_START, SWITCH_NEXT, SWITCH_PREVIOUS, SWITCH_END, OVERVIEW, DESKTOP }

interface PadScheduler {
    fun post(
        delayMs: Long,
        task: () -> Unit,
    ): Any

    fun cancel(token: Any?)
}

class PadTuning(
    var density: Float = 1f,
    var longPressMs: Long = 400,
    var doubleTapMs: Long = 300,
    var tapMs: Long = 250,
    var speed: Float = 1f,
    var naturalScroll: Boolean = true,
    var scrollStepDp: Float = 28f,
    var doubleTapWakes: Boolean = false,
) {
    fun gain(paceDp: Float) = speed * min(MAX_GAIN, BASE_GAIN + ACCEL_PER_DP * paceDp)

    companion object {
        const val BASE_GAIN = 1.3f
        const val ACCEL_PER_DP = 0.09f
        const val MAX_GAIN = 5f
        const val SLOP_DP = 8f
        const val START_DP = 2.5f
        const val SCROLL_DECIDE_DP = 6f
        const val SWITCH_START_DP = 40f
        const val SWITCH_STEP_DP = 80f
        const val SWIPE_DP = 50f
        const val FRAME_MS = 8.33f
        const val MOMENTUM_MIN_DP_S = 250f
        const val MOMENTUM_STOP_DP_S = 25f
        const val MOMENTUM_FRAME_MS = 16L
        const val MOMENTUM_DECAY = 0.94f
    }
}

class Touchpad(
    private val tuning: PadTuning,
    private val out: PadOutput,
    private val scheduler: PadScheduler,
) {
    private enum class State { IDLE, ONE, CURSOR, ARMED, HOLD, DRAG, TWO, SCROLL, THREE, SWITCHING, DONE }

    private var state = State.IDLE
    private var fingers = 0
    private var maxFingers = 0
    private var downAt = 0L
    private var lastMoveAt = 0L
    private var lastTapUp = -1_000_000L
    private var lastX = 0f
    private var lastY = 0f
    private var rebase = false
    private var travel = 0f
    private var startX = 0f
    private var startY = 0f
    private var switchSteps = 0
    private var axis = 0
    private var scrollTravelX = 0f
    private var scrollTravelY = 0f
    private var longPress: Any? = null
    private var momentum: Any? = null
    private var waitingClick: Any? = null
    private val velocity = Velocity()

    val pressed get() = state == State.DRAG

    fun touch(
        action: Int,
        time: Long,
        count: Int,
        xs: FloatArray,
        ys: FloatArray,
        index: Int = 0,
    ) {
        when (action) {
            DOWN -> down(time, count, xs, ys)
            POINTER_DOWN -> pointerDown(time, count, xs, ys)
            MOVE -> move(time, count, xs, ys)
            POINTER_UP -> pointerUp(time, count, xs, ys, index)
            UP -> up(time)
            CANCEL -> cancel()
        }
    }

    fun cancel() {
        scheduler.cancel(longPress)
        if (state == State.DRAG) out.button(BUTTON_PRIMARY, false)
        if (state == State.SWITCHING) out.gesture(PadGesture.SWITCH_END)
        state = State.IDLE
        fingers = 0
    }

    private fun centroid(
        count: Int,
        values: FloatArray,
        skip: Int = -1,
    ): Float {
        var sum = 0f
        var n = 0
        for (i in 0 until count) {
            if (i == skip) continue
            sum += values[i]
            n++
        }
        return if (n == 0) 0f else sum / n
    }

    private fun setLast(
        count: Int,
        xs: FloatArray,
        ys: FloatArray,
        skip: Int = -1,
    ) {
        lastX = centroid(count, xs, skip)
        lastY = centroid(count, ys, skip)
        rebase = false
    }

    private fun down(
        time: Long,
        count: Int,
        xs: FloatArray,
        ys: FloatArray,
    ) {
        stopMomentum()
        scheduler.cancel(waitingClick)
        waitingClick = null
        fingers = 1
        maxFingers = 1
        downAt = time
        lastMoveAt = time
        travel = 0f
        setLast(count, xs, ys)
        startX = lastX
        startY = lastY
        if (time - lastTapUp < tuning.doubleTapMs) {
            state = State.ARMED
        } else {
            state = State.ONE
            longPress = scheduler.post(tuning.longPressMs) { if (state == State.ONE) state = State.HOLD }
        }
    }

    private fun pointerDown(
        time: Long,
        count: Int,
        xs: FloatArray,
        ys: FloatArray,
    ) {
        fingers = count
        maxFingers = maxOf(maxFingers, count)
        scheduler.cancel(longPress)
        rebase = true
        when (state) {
            State.ONE, State.CURSOR, State.ARMED, State.HOLD, State.TWO -> {
                state = if (count >= 3) State.THREE else State.TWO
                travel = 0f
                setLast(count, xs, ys)
                startX = lastX
                startY = lastY
                axis = 0
                scrollTravelX = 0f
                scrollTravelY = 0f
                velocity.clear()
            }
            State.DRAG -> Unit
            State.SCROLL ->
                if (count >= 3) {
                    state = State.THREE
                    setLast(count, xs, ys)
                    startX = lastX
                    startY = lastY
                }
            else -> Unit
        }
        lastMoveAt = time
    }

    private fun pointerUp(
        time: Long,
        count: Int,
        xs: FloatArray,
        ys: FloatArray,
        index: Int,
    ) {
        fingers = count - 1
        when (state) {
            State.SCROLL -> if (fingers < 2) endScroll(time)
            State.SWITCHING -> if (fingers < 3) endSwitch()
            State.THREE -> if (fingers < 3 && travel >= PadTuning.SLOP_DP) state = State.DONE
            else -> Unit
        }
        setLast(count, xs, ys, index)
        rebase = false
    }

    private fun move(
        time: Long,
        count: Int,
        xs: FloatArray,
        ys: FloatArray,
    ) {
        if (rebase) {
            setLast(count, xs, ys)
            return
        }
        val x = centroid(count, xs)
        val y = centroid(count, ys)
        val d = tuning.density
        val dx = (x - lastX) / d
        val dy = (y - lastY) / d
        lastX = x
        lastY = y
        val step = abs(dx) + abs(dy)
        val interval = (time - lastMoveAt).coerceIn(4, 50)
        lastMoveAt = time
        travel += step
        when (state) {
            State.ONE ->
                if (travel >= PadTuning.START_DP) {
                    scheduler.cancel(longPress)
                    state = State.CURSOR
                    pointer(dx, dy, step, interval)
                }
            State.CURSOR -> pointer(dx, dy, step, interval)
            State.ARMED ->
                if (travel >= PadTuning.START_DP) {
                    state = State.DRAG
                    out.button(BUTTON_PRIMARY, true)
                    pointer(dx, dy, step, interval)
                }
            State.HOLD -> {
                state = State.DRAG
                out.button(BUTTON_PRIMARY, true)
                pointer(dx, dy, step, interval)
            }
            State.DRAG -> pointer(dx, dy, step, interval)
            State.TWO ->
                if (fingers >= 2 && travel >= PadTuning.SCROLL_DECIDE_DP) {
                    state = State.SCROLL
                    scrollBy(time, (x - startX) / d, (y - startY) / d)
                }
            State.SCROLL -> scrollBy(time, dx, dy)
            State.THREE -> if (fingers >= 3) three((x - startX) / d, (y - startY) / d)
            State.SWITCHING -> switching((x - startX) / d)
            else -> Unit
        }
    }

    private fun pointer(
        dx: Float,
        dy: Float,
        step: Float,
        interval: Long,
    ) {
        val pace = step * PadTuning.FRAME_MS / interval
        val gain = tuning.gain(pace)
        out.move(dx * gain, dy * gain)
    }

    private fun scrollBy(
        time: Long,
        dx: Float,
        dy: Float,
    ) {
        scrollTravelX += dx
        scrollTravelY += dy
        if (axis == 0 && hypot(scrollTravelX, scrollTravelY) >= PadTuning.SCROLL_DECIDE_DP) {
            axis =
                when {
                    abs(scrollTravelY) > 2 * abs(scrollTravelX) -> VERTICAL
                    abs(scrollTravelX) > 2 * abs(scrollTravelY) -> HORIZONTAL
                    else -> BOTH
                }
        }
        val h = if (axis == VERTICAL) 0f else dx
        val v = if (axis == HORIZONTAL) 0f else dy
        velocity.add(time, scrollTravelX, scrollTravelY)
        emitScroll(h, v)
    }

    private fun emitScroll(
        dx: Float,
        dy: Float,
    ) {
        if (dx == 0f && dy == 0f) return
        val step = tuning.scrollStepDp
        val h = if (tuning.naturalScroll) -dx / step else dx / step
        val v = if (tuning.naturalScroll) dy / step else -dy / step
        out.scroll(h, v)
    }

    private fun endScroll(time: Long) {
        state = State.DONE
        val (vx, vy) = velocity.rate(time)
        var mx = if (axis == VERTICAL) 0f else vx
        var my = if (axis == HORIZONTAL) 0f else vy
        if (hypot(mx, my) < PadTuning.MOMENTUM_MIN_DP_S) return
        fun frame() {
            val dt = PadTuning.MOMENTUM_FRAME_MS / 1000f
            emitScroll(mx * dt, my * dt)
            mx *= PadTuning.MOMENTUM_DECAY
            my *= PadTuning.MOMENTUM_DECAY
            momentum = if (hypot(mx, my) > PadTuning.MOMENTUM_STOP_DP_S) scheduler.post(PadTuning.MOMENTUM_FRAME_MS) { frame() } else null
        }
        momentum = scheduler.post(PadTuning.MOMENTUM_FRAME_MS) { frame() }
    }

    private fun stopMomentum() {
        scheduler.cancel(momentum)
        momentum = null
    }

    private fun three(
        dx: Float,
        dy: Float,
    ) {
        when {
            abs(dx) >= PadTuning.SWITCH_START_DP && abs(dx) > abs(dy) -> {
                state = State.SWITCHING
                switchSteps = 0
                out.gesture(PadGesture.SWITCH_START)
                switching(dx)
            }
            dy <= -PadTuning.SWIPE_DP && abs(dy) > abs(dx) -> {
                state = State.DONE
                out.gesture(PadGesture.OVERVIEW)
            }
            dy >= PadTuning.SWIPE_DP && abs(dy) > abs(dx) -> {
                state = State.DONE
                out.gesture(PadGesture.DESKTOP)
            }
        }
    }

    private fun switching(dx: Float) {
        val target = ((abs(dx) - PadTuning.SWITCH_START_DP) / PadTuning.SWITCH_STEP_DP).toInt() + 1
        val signed = if (dx >= 0) target else -target
        while (switchSteps < signed) {
            switchSteps++
            out.gesture(PadGesture.SWITCH_NEXT)
        }
        while (switchSteps > signed) {
            switchSteps--
            out.gesture(PadGesture.SWITCH_PREVIOUS)
        }
    }

    private fun endSwitch() {
        state = State.DONE
        out.gesture(PadGesture.SWITCH_END)
    }

    private fun up(time: Long) {
        scheduler.cancel(longPress)
        val quick = time - downAt < tuning.tapMs
        val still = travel < PadTuning.SLOP_DP
        when (state) {
            State.ONE, State.CURSOR ->
                if (quick && still) {
                    if (tuning.doubleTapWakes) {
                        waitingClick = scheduler.post(tuning.doubleTapMs) { click(BUTTON_PRIMARY) }
                    } else {
                        click(BUTTON_PRIMARY)
                    }
                    lastTapUp = time
                }
            State.ARMED ->
                if (still) {
                    if (tuning.doubleTapWakes) out.gesture(PadGesture.DOUBLE_TAP) else click(BUTTON_PRIMARY)
                    lastTapUp = -1_000_000L
                }
            State.HOLD -> click(BUTTON_SECONDARY)
            State.DRAG -> out.button(BUTTON_PRIMARY, false)
            State.TWO -> if (quick && still) click(BUTTON_SECONDARY)
            State.THREE -> if (quick && still && maxFingers >= 3) out.gesture(PadGesture.TAP3)
            State.SCROLL -> endScroll(time)
            State.SWITCHING -> endSwitch()
            else -> Unit
        }
        state = State.IDLE
        fingers = 0
    }

    private fun click(button: Int) {
        out.button(button, true)
        out.button(button, false)
    }

    private class Velocity {
        private val times = LongArray(SIZE)
        private val xs = FloatArray(SIZE)
        private val ys = FloatArray(SIZE)
        private var head = -1
        private var count = 0

        fun clear() {
            count = 0
            head = -1
        }

        fun add(
            time: Long,
            x: Float,
            y: Float,
        ) {
            head = (head + 1) % SIZE
            times[head] = time
            xs[head] = x
            ys[head] = y
            if (count < SIZE) count++
        }

        fun rate(now: Long): Pair<Float, Float> {
            if (count < 2 || now - times[head] > STALE_MS) return 0f to 0f
            var oldest = head
            for (i in 1 until count) {
                val k = (head - i + SIZE) % SIZE
                if (times[head] - times[k] > WINDOW_MS) break
                oldest = k
            }
            val dt = times[head] - times[oldest]
            if (dt <= 0) return 0f to 0f
            return (xs[head] - xs[oldest]) * 1000f / dt to (ys[head] - ys[oldest]) * 1000f / dt
        }

        companion object {
            const val SIZE = 16
            const val WINDOW_MS = 100L
            const val STALE_MS = 60L
        }
    }

    companion object {
        const val DOWN = 0
        const val UP = 1
        const val MOVE = 2
        const val CANCEL = 3
        const val POINTER_DOWN = 5
        const val POINTER_UP = 6
        const val BUTTON_PRIMARY = 1
        const val BUTTON_SECONDARY = 2
        const val BUTTON_TERTIARY = 4
        private const val VERTICAL = 1
        private const val HORIZONTAL = 2
        private const val BOTH = 3
    }
}

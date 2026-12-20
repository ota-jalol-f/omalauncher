package dev.omalauncher.wayland

import android.os.Handler
import android.os.HandlerThread
import android.view.Choreographer
import android.view.Display
import androidx.annotation.AnyThread
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.roundToInt

data class Layer(
    val surface: Surface,
    val store: PixelStore?,
    val gpu: GpuStore?,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val scale: Float,
    val inPopup: Boolean,
    val source: SourceRect? = null,
)

private val NO_VIEW = ViewState()

internal fun Layer.sourceIn(
    storeWidth: Int,
    storeHeight: Int,
): IntArray {
    val s = source ?: return intArrayOf(0, 0, storeWidth, storeHeight)
    val x = s.x.toInt().coerceIn(0, storeWidth - 1)
    val y = s.y.toInt().coerceIn(0, storeHeight - 1)
    return intArrayOf(x, y, s.width.roundToInt().coerceIn(1, storeWidth - x), s.height.roundToInt().coerceIn(1, storeHeight - y))
}

data class SurfaceHit(
    val surface: Surface,
    val x: Float,
    val y: Float,
    val inPopup: Boolean = false,
    val scale: Float = 1f,
)

/** Some Linux apps can't get as small as a phone screen: a minimum size wider than a phone, a big dialog. */
internal fun fitScale(
    w: Int,
    h: Int,
    viewW: Int,
    viewH: Int,
): Float = if (w <= 0 || h <= 0 || viewW <= 0 || viewH <= 0) 1f else minOf(1f, viewW.toFloat() / w, viewH.toFloat() / h)

internal fun cropped(
    x: Int,
    y: Int,
    w: Int,
    h: Int,
    storeWidth: Int,
    storeHeight: Int,
    viewWidth: Int,
    viewHeight: Int,
): IntArray? {
    val left = maxOf(x, 0)
    val top = maxOf(y, 0)
    val right = minOf(x + w, viewWidth)
    val bottom = minOf(y + h, viewHeight)
    if (left >= right || top >= bottom) return null
    fun across(at: Int) = ((at - x).toLong() * storeWidth / w).toInt()
    fun down(at: Int) = ((at - y).toLong() * storeHeight / h).toInt()
    return intArrayOf(across(left), down(top), across(right), down(bottom), left, top, right, bottom)
}

private fun whole(
    rect: IntArray,
    out: IntArray,
): Int {
    rect.copyInto(out, 0, 0, 4)
    return 1
}

internal fun uncovered(
    rect: IntArray,
    left: Int,
    top: Int,
    right: Int,
    bottom: Int,
    out: IntArray,
): Int {
    val (l, t, r, b) = rect
    val cl = maxOf(left, l)
    val ct = maxOf(top, t)
    val cr = minOf(right, r)
    val cb = minOf(bottom, b)
    if (cl >= cr || ct >= cb) return whole(rect, out)
    var n = put(out, 0, l, t, r, ct)
    n = put(out, n, l, ct, cl, cb)
    n = put(out, n, cr, ct, r, cb)
    return put(out, n, l, cb, r, b)
}

private fun put(
    out: IntArray,
    n: Int,
    x0: Int,
    y0: Int,
    x1: Int,
    y1: Int,
): Int {
    if (x0 >= x1 || y0 >= y1) return n
    out[n * 4] = x0
    out[n * 4 + 1] = y0
    out[n * 4 + 2] = x1
    out[n * 4 + 3] = y1
    return n + 1
}

class WindowRenderer(
    private val server: WaylandServer,
    private val window: XdgToplevel,
    private val translucent: Boolean = false,
    private val display: () -> Display? = { null },
) {
    private val pacer = FramePacer(LINUX_APP_FPS)
    private var vsyncPeriod = 1_000_000_000L / 60
    private var periodRead = Long.MIN_VALUE / 2

    private val thread = HandlerThread("wl-render").apply { start() }
    private val handler = Handler(thread.looper)
    private var choreographer: Choreographer? = null
    private val frameRequested = AtomicBoolean(false)

    private val lock = ReentrantLock()
    private var native = 0L
    private var onScreen: android.view.Surface? = null
    private var gpuLayers = 0L
    private val uploads = HashMap<PixelStore, GpuStore>()
    private var width = 0
    private var height = 0

    @Volatile
    var background = 0xFF1A1B26.toInt()
        set(value) {
            if (value == field) return
            field = value
            redrawAll = true
            requestFrame()
        }

    @Volatile
    var visibleHeight = 0

    private var drawn: List<Layer> = emptyList()

    @Volatile
    private var redrawAll = true
    private val dirty = IntArray(4)
    private val fills = IntArray(16)

    private var buffers = BufferDamage()
    private val callback = Choreographer.FrameCallback(::frame)

    @Volatile
    var scene: List<Layer> = emptyList()
        private set

    fun attach(
        surface: android.view.Surface,
        w: Int,
        h: Int,
    ) {
        lock.withLock {
            if (native != 0L) Native.windowRelease(native)
            native = Native.windowCreate(surface, w, h, translucent)
            width = w
            height = h
            buffers = BufferDamage()
            leaveGpu()
            onScreen = surface
            redrawAll = true
        }
        requestFrame()
    }

    /** SurfaceHolder requires that no frame uses the surface once this returns. */
    fun detach() =
        lock.withLock {
            leaveGpu()
            onScreen = null
            if (native != 0L) Native.windowRelease(native)
            native = 0L
        }

    fun release() {
        detach()
        thread.quitSafely()
    }

    @AnyThread
    fun requestFrame() {
        if (!frameRequested.compareAndSet(false, true)) return
        handler.post {
            val c = choreographer ?: Choreographer.getInstance().also { choreographer = it }
            c.postFrameCallback(callback)
        }
    }

    private fun frame(nanos: Long) {
        if (nanos - periodRead > 1_000_000_000L) {
            periodRead = nanos
            display()?.refreshRate?.takeIf { it >= 1f }?.let { vsyncPeriod = (1_000_000_000L / it).toLong() }
        }
        if (!pacer.draws(nanos, vsyncPeriod)) {
            choreographer?.postFrameCallback(callback)
            return
        }
        frameRequested.set(false)
        lock.withLock {
            if (native == 0L) return
            val layers = synchronized(server) { buildScene() }
            if (layers.any { it.gpu != null }) {
                showOnGpu(layers)
            } else {
                if (gpuLayers != 0L) {
                    leaveGpu()
                    redrawAll = true
                }
                redrawAll = collectDirty(layers) && !draw(layers)
            }
            drawn = layers
            scene = layers
        }
        synchronized(server) {
            val time = (nanos / 1_000_000).toInt()
            for (l in scene) {
                l.surface.flushFrames(time)
                l.surface.presented(nanos + vsyncPeriod, vsyncPeriod)
            }
        }
    }

    private fun showOnGpu(layers: List<Layer>) {
        if (gpuLayers == 0L) {
            gpuLayers = onScreen?.let(GpuFrames::layersCreate) ?: 0L
            redrawAll = true
        }
        if (redrawAll) {
            collectDirty(emptyList())
            redrawAll = !draw(emptyList())
        }
        uploads.keys.retainAll { pixels -> layers.any { it.store === pixels }.also { if (!it) uploads[pixels]?.free() } }
        val shown =
            layers
                .filter { it.x < width && it.y < height && it.x + it.width > 0 && it.y + it.height > 0 && it.width > 0 && it.height > 0 }
                .mapNotNull { layer -> (layer.gpu ?: layer.store?.let(::uploaded))?.let { layer to it } }
        val places = IntArray(shown.size * 8)
        shown.forEachIndexed { i, (l, store) ->
            val (sx, sy, sw, sh) = l.sourceIn(store.width, store.height)
            cropped(l.x, l.y, l.width, l.height, sw, sh, width, height)?.let {
                it[0] += sx
                it[1] += sy
                it[2] += sx
                it[3] += sy
                it.copyInto(places, i * 8)
            }
        }
        holding(shown.map { it.second }) { stores -> GpuFrames.layersShow(gpuLayers, stores, places, stores.size) }
    }

    private fun holding(
        stores: List<GpuStore>,
        block: (LongArray) -> Unit,
    ) {
        val ptrs = LongArray(stores.size)
        fun hold(i: Int) {
            if (i == stores.size) return if (ptrs.all { it != 0L }) block(ptrs) else Unit
            synchronized(stores[i]) {
                ptrs[i] = stores[i].ptr
                hold(i + 1)
            }
        }
        hold(0)
    }

    private fun uploaded(pixels: PixelStore): GpuStore? =
        synchronized(pixels) {
            if (pixels.ptr == 0L) return null
            val known = uploads[pixels]
            val store = known ?: GpuStore(pixels.width, pixels.height, pixels.opaque, mapped = true).also { uploads[pixels] = it }
            if (pixels.takeDamage() != null || known == null) GpuFrames.storePixels(store.ptr, pixels.ptr)
            store
        }

    private fun leaveGpu() {
        if (gpuLayers != 0L) GpuFrames.layersFree(gpuLayers)
        gpuLayers = 0L
        uploads.values.forEach(GpuStore::free)
        uploads.clear()
    }

    fun picture() = scene.firstOrNull { it.surface === window.surface }?.gpu?.picture()

    private fun collectDirty(layers: List<Layer>): Boolean {
        var l = Int.MAX_VALUE
        var t = Int.MAX_VALUE
        var r = Int.MIN_VALUE
        var b = Int.MIN_VALUE
        for (layer in layers) {
            val store = layer.store ?: continue
            val d = synchronized(store) { store.takeDamage() } ?: continue
            val (left, top, w, h) = layer.sourceIn(store.width, store.height)
            val sx = layer.width.toFloat() / w
            val sy = layer.height.toFloat() / h
            l = minOf(l, layer.x + ((d[0] - left) * sx).toInt())
            t = minOf(t, layer.y + ((d[1] - top) * sy).toInt())
            r = maxOf(r, layer.x + kotlin.math.ceil((d[2] - left) * sx).toInt())
            b = maxOf(b, layer.y + kotlin.math.ceil((d[3] - top) * sy).toInt())
        }
        if (redrawAll || layers != drawn) {
            l = 0
            t = 0
            r = width
            b = height
        }
        dirty[0] = l.coerceAtLeast(0)
        dirty[1] = t.coerceAtLeast(0)
        dirty[2] = r.coerceAtMost(width)
        dirty[3] = b.coerceAtMost(height)
        return dirty[0] < dirty[2] && dirty[1] < dirty[3]
    }

    private fun draw(layers: List<Layer>): Boolean {
        val buffer = Native.windowBegin(native)
        if (buffer == 0L) return false
        buffers.repaint(buffer, Native.windowCanary(native), dirty, width, height)
        var cleared = false
        for (layer in layers) {
            val store = layer.store ?: continue
            synchronized(store) {
                val live = store.ptr != 0L
                if (!cleared) {
                    val covers = live && (store.opaque || Native.storeOpaque(store.ptr))
                    val n = if (covers) uncovered(dirty, layer.x, layer.y, layer.x + layer.width, layer.y + layer.height, fills) else whole(dirty, fills)
                    Native.windowClear(native, dirty, fills, n, background)
                    cleared = true
                }
                if (live) Native.windowBlit(native, store.ptr, layer.x, layer.y, layer.width, layer.height, layer.sourceIn(store.width, store.height), store.opaque)
            }
        }
        if (!cleared) Native.windowClear(native, dirty, fills, whole(dirty, fills), background)
        buffers.drawn(buffer, Native.windowCanary(native))
        Native.windowEnd(native)
        return true
    }

    private fun buildScene(): List<Layer> {
        val g = window.xdg.effectiveGeometry
        val output = server.output.factor
        val scale = output * fitScale((g.width * output).roundToInt(), (g.height * output).roundToInt(), width, visibleBottom())
        val layers = ArrayList<Layer>()
        addTree(layers, window.surface, -g.x * scale, -g.y * scale, scale, inPopup = false)
        for (popup in server.popups) {
            if (server.toplevelOf(popup.surface) !== window) continue
            val origin = geometryOrigin(popup.xdg, scale) ?: continue
            val pg = popup.xdg.effectiveGeometry
            addTree(layers, popup.surface, origin.first - pg.x * scale, origin.second - pg.y * scale, scale, inPopup = true)
        }
        return layers
    }

    private fun addTree(
        layers: MutableList<Layer>,
        surface: Surface,
        x: Float,
        y: Float,
        scale: Float,
        inPopup: Boolean,
    ) {
        for (sub in surface.children) if (sub.below) addTree(layers, sub.surface, x + sub.x * scale, y + sub.y * scale, scale, inPopup)
        val store = surface.store
        val gpu = surface.gpu
        val view = surface.view
        val plain = view == NO_VIEW
        val w = if (plain) (store?.width ?: gpu?.width ?: surface.bufferWidth) * scale / surface.bufferScale else surface.width * scale
        val h = if (plain) (store?.height ?: gpu?.height ?: surface.bufferHeight) * scale / surface.bufferScale else surface.height * scale
        val left = x.roundToInt()
        val top = y.roundToInt()
        val b = surface.bufferScale
        val source = view.source?.let { if (b == 1) it else SourceRect(it.x * b, it.y * b, it.width * b, it.height * b) }
        layers += Layer(surface, store, gpu, left, top, (x + w).roundToInt() - left, (y + h).roundToInt() - top, scale, inPopup, source)
        for (sub in surface.children) if (!sub.below) addTree(layers, sub.surface, x + sub.x * scale, y + sub.y * scale, scale, inPopup)
    }

    private fun geometryOrigin(
        xdg: XdgSurface,
        scale: Float,
        depth: Int = 0,
    ): Pair<Float, Float>? {
        if (xdg.toplevel === window) return 0f to 0f
        val popup = xdg.popup ?: return null
        if (depth >= MAX_NESTING) return null
        val parent = geometryOrigin(popup.parent ?: return null, scale, depth + 1) ?: return null
        val p = popup.position
        val x = (parent.first + p.x * scale).coerceIn(0f, (width - p.width * scale).coerceAtLeast(0f))
        val y = (parent.second + p.y * scale).coerceIn(0f, (visibleBottom() - p.height * scale).coerceAtLeast(0f))
        return x to y
    }

    private fun visibleBottom() = visibleHeight.takeIf { it in 1..height } ?: height

    fun hitTest(
        x: Float,
        y: Float,
    ): SurfaceHit? {
        val layers = scene
        for (l in layers.asReversed()) {
            if ((l.store == null && l.gpu == null) || l.surface.destroyed || x < l.x || y < l.y || x >= l.x + l.width || y >= l.y + l.height) continue
            val lx = (x - l.x) / l.scale
            val ly = (y - l.y) / l.scale
            if (!l.surface.takesInput(lx, ly)) continue
            return SurfaceHit(l.surface, lx, ly, l.inPopup, l.scale)
        }
        val base = layers.firstOrNull { it.surface === window.surface } ?: return null
        return SurfaceHit(base.surface, (x - base.x) / base.scale, (y - base.y) / base.scale, scale = base.scale)
    }

    fun hitOn(
        surface: Surface,
        x: Float,
        y: Float,
    ): SurfaceHit? = scene.firstOrNull { it.surface === surface }?.let { SurfaceHit(surface, (x - it.x) / it.scale, (y - it.y) / it.scale, it.inPopup, it.scale) }

    private companion object {
        /** Linux apps draw in software under proot: following a 120 Hz screen took twice the CPU and battery. */
        const val LINUX_APP_FPS = 60
    }
}

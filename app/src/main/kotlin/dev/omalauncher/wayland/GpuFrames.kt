package dev.omalauncher.wayland

import android.graphics.Bitmap
import android.hardware.HardwareBuffer
import android.view.Surface
import androidx.annotation.Keep
import java.util.concurrent.ConcurrentHashMap

object GpuFrames {
    val ready: Boolean by lazy {
        runCatching {
            System.loadLibrary("gpuframes")
            available()
        }.getOrDefault(false)
    }

    @JvmStatic private external fun available(): Boolean

    @JvmStatic external fun bufferImport(fd: Int, width: Int, height: Int, offset: Int, stride: Int, bgra: Boolean): Long

    @JvmStatic external fun bufferFree(buffer: Long)

    @JvmStatic external fun storeCreate(width: Int, height: Int, opaque: Boolean, mapped: Boolean): Long

    @JvmStatic external fun storeFree(store: Long)

    @JvmStatic external fun storeTake(store: Long, buffer: Long): Boolean

    @JvmStatic external fun storePixels(store: Long, pixels: Long): Boolean

    @JvmStatic external fun storeBuffer(store: Long): HardwareBuffer?

    @JvmStatic external fun layersCreate(surface: Surface): Long

    @JvmStatic external fun layersShow(layers: Long, stores: LongArray, places: IntArray, count: Int): Boolean

    @JvmStatic external fun layersFree(layers: Long)

    @JvmStatic external fun tableFile(data: ByteArray): Int

    @JvmStatic external fun frameCreate(width: Int, height: Int, format: Int, compressed: Boolean): Long

    @JvmStatic external fun frameOf(fd: Int, width: Int, height: Int): Long

    @JvmStatic external fun frameShare(frame: Long, layout: LongArray): Int

    @JvmStatic external fun frameFree(frame: Long)

    @JvmStatic external fun storeFrame(store: Long, frame: Long)

    private val onScreen = ConcurrentHashMap<Long, HardwareWlBuffer>()

    fun show(
        store: GpuStore,
        buffer: HardwareWlBuffer,
    ) {
        synchronized(store) {
            if (store.ptr == 0L) return
            onScreen[buffer.frame] = buffer
            storeFrame(store.ptr, buffer.frame)
        }
    }

    @Keep
    @JvmStatic
    fun released(frame: Long) {
        onScreen.remove(frame)?.release()
    }
}

class GpuStore(
    val width: Int,
    val height: Int,
    val opaque: Boolean,
    mapped: Boolean = false,
) {
    var ptr = GpuFrames.storeCreate(width, height, opaque, mapped)
        private set

    fun picture(): Bitmap? = synchronized(this) { if (ptr == 0L) null else GpuFrames.storeBuffer(ptr)?.use { Bitmap.wrapHardwareBuffer(it, null) } }

    @Synchronized
    fun free() {
        if (ptr != 0L) GpuFrames.storeFree(ptr)
        ptr = 0
    }
}

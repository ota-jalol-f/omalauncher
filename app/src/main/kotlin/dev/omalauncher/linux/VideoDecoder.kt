package dev.omalauncher.linux

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.util.Log
import androidx.annotation.WorkerThread
import java.io.File

object VideoDecoder {
    private const val DRIVERS = "/usr/local/lib/dri"
    const val ASSET = "video/omalauncher_drv_video.so"
    const val DRIVER = "$DRIVERS/omalauncher_drv_video.so"
    private const val SOCKET = "omalauncher-video"
    const val DEVICE = "video10"
    val env = listOf("LIBVA_DRIVER_NAME=omalauncher", "LIBVA_DRIVERS_PATH=$DRIVERS", "MOZ_DISABLE_RDD_SANDBOX=1")

    private val mimes = arrayOf("video/avc", "video/hevc", "video/x-vnd.on2.vp9", "video/av01", "video/x-vnd.on2.vp8")

    @Volatile var listening = false
        private set

    @JvmStatic private external fun device(path: String): Boolean

    fun bindings(runtimeDir: File): Map<String, File> = File(runtimeDir, DEVICE).takeIf { listening && it.exists() }?.let { mapOf("/dev/$DEVICE" to it) }.orEmpty()

    @JvmStatic private external fun listen(
        path: String,
        decoders: Array<String?>,
    ): Boolean

    @WorkerThread
    @Synchronized
    fun start(runtimeDir: File) {
        if (listening) return
        val decoders = hardware(MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos)
        Log.i("video", "decoders for Linux: ${decoders.filterNotNull()}")
        if (decoders.all { it == null }) return
        listening =
            runCatching {
                System.loadLibrary("videodecode")
                listen(File(runtimeDir, SOCKET).path, decoders) && device(File(runtimeDir, DEVICE).path)
            }.onFailure { Log.w("video", "Linux decodes video on the CPU", it) }.getOrDefault(false)
    }

    private fun hardware(codecs: Array<MediaCodecInfo>) =
        Array(mimes.size) { i ->
            codecs.firstOrNull { c -> !c.isEncoder && c.isHardwareAccelerated && !c.name.endsWith(".secure") && c.supportedTypes.any { it.equals(mimes[i], ignoreCase = true) } }?.name
        }
}

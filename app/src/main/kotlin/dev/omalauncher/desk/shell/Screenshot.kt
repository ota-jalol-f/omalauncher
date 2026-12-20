package dev.omalauncher.desk.shell

import android.annotation.SuppressLint
import android.hardware.display.DisplayManager
import android.os.ParcelFileDescriptor
import android.view.Display

@SuppressLint("PrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi", "DiscouragedPrivateApi")
internal object Screenshot {
    fun write(
        displays: DisplayManager,
        display: Int,
        to: ParcelFileDescriptor,
    ) {
        val unique = displays.getDisplay(display)?.let { Display::class.java.getMethod("getUniqueId").invoke(it) as String }.orEmpty()
        val id = physicalId(unique, ProcessBuilder("dumpsys", "SurfaceFlinger", "--display-id").start().inputStream.readBytes().decodeToString()) ?: error("no screen for $unique")
        ParcelFileDescriptor.AutoCloseOutputStream(to).use { out ->
            val process = ProcessBuilder("screencap", "-d", id).start()
            process.inputStream.copyTo(out, 1 shl 20)
            process.waitFor()
        }
    }

    internal fun physicalId(
        unique: String,
        listing: String,
    ): String? =
        unique.substringAfter("local:", "").ifEmpty { null }
            ?: listing.lineSequence().firstOrNull { it.contains("Virtual display", ignoreCase = true) }?.let { Regex("\\d+").find(it)?.value }
}

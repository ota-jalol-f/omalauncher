package dev.omalauncher.ui.desk

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import androidx.annotation.WorkerThread
import dev.omalauncher.Runtime
import java.io.File

class DeskWallpapers(
    private val context: Context,
    private val runtime: Runtime,
    private val prefs: DeskPrefs,
) {
    val own = File(File(context.filesDir, "desk"), "wallpaper")

    fun themed(): List<File> = runtime.themes.current?.backgrounds().orEmpty()

    fun fileOf(key: String): File? =
        when {
            key == DeskPrefs.WALLPAPER_THEME -> runtime.themes.backdrop
            key == DeskPrefs.WALLPAPER_FILE -> own
            key.startsWith(DeskPrefs.WALLPAPER_BACKGROUND) -> runtime.themes.current?.backgroundNamed(key.removePrefix(DeskPrefs.WALLPAPER_BACKGROUND)) ?: runtime.themes.backdrop
            else -> null
        }?.takeIf { it.isFile }

    @WorkerThread
    fun picture(
        key: String,
        width: Int,
    ): Drawable? {
        val file = fileOf(key) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= width) sample *= 2
        val bitmap: Bitmap? = runCatching { BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) }.getOrNull()
        return bitmap?.let { BitmapDrawable(context.resources, it) }
    }

    fun painted(key: String): Drawable {
        if (key.startsWith("#")) return ColorDrawable(key.drop(1).toLong(16).toInt() or 0xFF000000.toInt())
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, GRADIENTS[key] ?: GRADIENTS.getValue("dusk"))
    }

    @WorkerThread
    fun keep(uri: Uri) = keep { context.contentResolver.openInputStream(uri)!! }

    @WorkerThread
    fun keep(file: File) = keep { file.inputStream() }

    private fun keep(open: () -> java.io.InputStream): Boolean {
        val fresh = File(own.path + ".new")
        own.parentFile?.mkdirs()
        val copied = runCatching { open().use { input -> fresh.outputStream().use { input.copyTo(it) } } }.isSuccess
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (copied) BitmapFactory.decodeFile(fresh.path, bounds)
        if (!copied || bounds.outWidth <= 0 || !fresh.renameTo(own)) {
            fresh.delete()
            return false
        }
        prefs.wallpaper = DeskPrefs.WALLPAPER_FILE
        return true
    }

    companion object {
        private fun colors(vararg rgb: Int) = IntArray(rgb.size) { rgb[it] or 0xFF000000.toInt() }

        val GRADIENTS =
            linkedMapOf(
                "dusk" to colors(0x16233F, 0x35204A, 0x0E3A3C),
                "ocean" to colors(0x0B2A4A, 0x145374, 0x1B8A8F),
                "sunset" to colors(0x3B1C4A, 0xA8435C, 0xE79A5B),
                "aurora" to colors(0x0E1B33, 0x1F6F6B, 0x7A4FA3),
                "forest" to colors(0x0F2318, 0x1D3B2A, 0x4C7A4F),
                "graphite" to colors(0x17181C, 0x26272D, 0x3D3F48),
            )
        val COLORS = listOf("#101014", "#1F2A44", "#1E3A34", "#4A2B3C", "#6B7280", "#E8E3D9")
    }
}

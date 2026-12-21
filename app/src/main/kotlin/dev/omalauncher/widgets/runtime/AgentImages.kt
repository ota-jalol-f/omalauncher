package dev.omalauncher.widgets.runtime

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.Base64
import androidx.annotation.WorkerThread
import java.io.ByteArrayOutputStream
import java.io.File

object AgentImages {
    const val LONG_SIDE_CLAUDE_SCALES_DOWN_PAST = 1568

    @WorkerThread
    fun encode(file: File): AgentImage? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= LONG_SIDE_CLAUDE_SCALES_DOWN_PAST) sample *= 2
        val decoded = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val scale = minOf(1f, LONG_SIDE_CLAUDE_SCALES_DOWN_PAST.toFloat() / maxOf(decoded.width, decoded.height))
        val turn = exifRotation(file)
        val matrix = Matrix().apply {
            postScale(scale, scale)
            postRotate(turn.toFloat())
        }
        val fitted = if (scale < 1f || turn != 0) Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true) else decoded
        val out = ByteArrayOutputStream()
        fitted.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)
        if (fitted !== decoded) fitted.recycle()
        decoded.recycle()
        return AgentImage("image/jpeg", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
    }

    private fun exifRotation(file: File): Int =
        when (runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90
            ExifInterface.ORIENTATION_ROTATE_180 -> 180
            ExifInterface.ORIENTATION_ROTATE_270 -> 270
            else -> 0
        }

    private const val QUALITY = 85
}

data class AgentImage(
    val mediaType: String,
    val base64: String,
)

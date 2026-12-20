package dev.omalauncher.ui.desk

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val HEADER = 16
private const val RGBA = 1
private const val LARGEST = 16384

internal class RawPicture(
    val width: Int,
    val height: Int,
    val pixels: ByteBuffer,
)

internal fun readRawPicture(from: InputStream): RawPicture? {
    val input = DataInputStream(from)
    val header = ByteArray(HEADER)
    if (runCatching { input.readFully(header) }.isFailure) return null
    val ints = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
    val width = ints.int
    val height = ints.int
    if (width !in 1..LARGEST || height !in 1..LARGEST || ints.int != RGBA) return null
    val pixels = ByteArray(width * height * 4)
    if (runCatching { input.readFully(pixels) }.isFailure) return null
    return RawPicture(width, height, ByteBuffer.wrap(pixels))
}

internal fun RawPicture.bitmap(): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { it.copyPixelsFromBuffer(pixels) }

internal fun Bitmap.cut(
    area: Rect,
    radius: Float = 0f,
): Bitmap {
    val inside = Rect(area)
    if (!inside.intersect(0, 0, width, height)) return this
    if (radius <= 0f) return Bitmap.createBitmap(this, inside.left, inside.top, inside.width(), inside.height())
    val out = Bitmap.createBitmap(inside.width(), inside.height(), Bitmap.Config.ARGB_8888)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.shader = BitmapShader(this, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    val canvas = Canvas(out)
    canvas.translate(-inside.left.toFloat(), -inside.top.toFloat())
    canvas.drawRoundRect(RectF(inside), radius, radius, paint)
    return out
}

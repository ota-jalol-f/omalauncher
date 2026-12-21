package dev.omalauncher.ui

import android.content.Context
import android.graphics.Bitmap
import android.view.PointerIcon
import dev.omalauncher.wayland.Cursor
import dev.omalauncher.wayland.CursorShape
import dev.omalauncher.wayland.Native
import dev.omalauncher.wayland.Surface
import java.nio.ByteBuffer

class CursorLook(
    val shape: CursorShape,
    val picture: Bitmap? = null,
    val hotX: Float = 0f,
    val hotY: Float = 0f,
    val hidden: Boolean = false,
) {
    fun icon(context: Context): PointerIcon =
        when {
            hidden -> PointerIcon.getSystemIcon(context, PointerIcon.TYPE_NULL)
            picture != null -> PointerIcon.create(picture, hotX.coerceIn(0f, picture.width - 1f), hotY.coerceIn(0f, picture.height - 1f))
            else -> PointerIcon.getSystemIcon(context, systemType(shape))
        }

    companion object {
        val ARROW = CursorLook(CursorShape.DEFAULT)

        fun of(
            cursor: Cursor,
            factor: Float,
        ): CursorLook =
            when (cursor) {
                Cursor.Default -> ARROW
                Cursor.Hidden -> CursorLook(CursorShape.DEFAULT, hidden = true)
                is Cursor.Named -> CursorLook(cursor.shape)
                is Cursor.Picture -> picture(cursor.surface, factor)?.let { CursorLook(CursorShape.DEFAULT, it, cursor.hotX * factor, cursor.hotY * factor) } ?: ARROW
            }

        fun picture(
            surface: Surface,
            factor: Float,
        ): Bitmap? {
            val store = surface.store
            val whole =
                if (store == null) {
                    surface.gpu?.picture()?.copy(Bitmap.Config.ARGB_8888, false)
                } else {
                    synchronized(store) {
                        if (store.ptr == 0L) return null
                        val pixels = ByteBuffer.allocateDirect(store.width * store.height * 4)
                        Native.storeRead(store.ptr, pixels)
                        Bitmap.createBitmap(store.width, store.height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(pixels) }
                    }
                } ?: return null
            val width = Math.round(surface.width * factor).coerceAtLeast(1)
            val height = Math.round(surface.height * factor).coerceAtLeast(1)
            return if (width == whole.width && height == whole.height) whole else Bitmap.createScaledBitmap(whole, width, height, true)
        }

        private fun systemType(shape: CursorShape) =
            when (shape) {
                CursorShape.DEFAULT -> PointerIcon.TYPE_ARROW
                CursorShape.CONTEXT_MENU -> PointerIcon.TYPE_CONTEXT_MENU
                CursorShape.HELP -> PointerIcon.TYPE_HELP
                CursorShape.POINTER -> PointerIcon.TYPE_HAND
                CursorShape.PROGRESS, CursorShape.WAIT -> PointerIcon.TYPE_WAIT
                CursorShape.CELL -> PointerIcon.TYPE_CELL
                CursorShape.CROSSHAIR -> PointerIcon.TYPE_CROSSHAIR
                CursorShape.TEXT -> PointerIcon.TYPE_TEXT
                CursorShape.VERTICAL_TEXT -> PointerIcon.TYPE_VERTICAL_TEXT
                CursorShape.ALIAS -> PointerIcon.TYPE_ALIAS
                CursorShape.COPY -> PointerIcon.TYPE_COPY
                CursorShape.MOVE, CursorShape.ALL_SCROLL -> PointerIcon.TYPE_ALL_SCROLL
                CursorShape.NO_DROP, CursorShape.NOT_ALLOWED -> PointerIcon.TYPE_NO_DROP
                CursorShape.GRAB -> PointerIcon.TYPE_GRAB
                CursorShape.GRABBING -> PointerIcon.TYPE_GRABBING
                CursorShape.E_RESIZE, CursorShape.W_RESIZE, CursorShape.EW_RESIZE, CursorShape.COL_RESIZE -> PointerIcon.TYPE_HORIZONTAL_DOUBLE_ARROW
                CursorShape.N_RESIZE, CursorShape.S_RESIZE, CursorShape.NS_RESIZE, CursorShape.ROW_RESIZE -> PointerIcon.TYPE_VERTICAL_DOUBLE_ARROW
                CursorShape.NE_RESIZE, CursorShape.SW_RESIZE, CursorShape.NESW_RESIZE -> PointerIcon.TYPE_TOP_RIGHT_DIAGONAL_DOUBLE_ARROW
                CursorShape.NW_RESIZE, CursorShape.SE_RESIZE, CursorShape.NWSE_RESIZE -> PointerIcon.TYPE_TOP_LEFT_DIAGONAL_DOUBLE_ARROW
                CursorShape.ZOOM_IN -> PointerIcon.TYPE_ZOOM_IN
                CursorShape.ZOOM_OUT -> PointerIcon.TYPE_ZOOM_OUT
            }
    }
}

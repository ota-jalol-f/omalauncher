package dev.omalauncher.ui.desk

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import dev.omalauncher.DeskIntentActivity
import dev.omalauncher.R
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.concurrent.thread

class Shot(
    val picture: Bitmap,
    val uri: Uri,
)

class Screenshots(
    private val host: DeskHost,
) {
    private val context: Context get() = host.context

    fun take(
        screen: DeskScreen,
        area: Rect? = null,
        radius: Float = 0f,
    ) {
        screen.afterClean {
            val display = screen.display.displayId
            thread(name = "desk-screenshot") {
                val whole = host.shell.screenshot(display) { readRawPicture(it) }?.bitmap()
                screen.root.post { screen.cleaned() }
                val picture = whole?.let { if (area == null) it else it.cut(area, radius) }
                val uri = picture?.let(::save)
                screen.root.post {
                    if (picture == null || uri == null) return@post screen.showNotice(context.getString(R.string.desk_shot_failed))
                    if (host.prefs.shotCopies) copy(uri)
                    screen.showShot(Shot(picture, uri))
                }
            }
        }
    }

    private fun save(picture: Bitmap): Uri? {
        val resolver = context.contentResolver
        val name = "Screenshot_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")) + ".png"
        val values =
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, PNG)
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Screenshots")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        return runCatching {
            val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)!!
            resolver.openOutputStream(uri)!!.use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            uri
        }.onFailure { Log.w("desk-screenshot", "can't save", it) }.getOrNull()
    }

    fun copy(uri: Uri) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newUri(context.contentResolver, "screenshot", uri))
    }

    fun delete(shot: Shot) {
        thread(name = "desk-screenshot-delete") { runCatching { context.contentResolver.delete(shot.uri, null, null) } }
    }

    fun open(
        screen: DeskScreen,
        shot: Shot,
    ) = show(screen, Intent(Intent.ACTION_VIEW).setDataAndType(shot.uri, PNG).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))

    fun share(
        screen: DeskScreen,
        shot: Shot,
    ) {
        val send = Intent(Intent.ACTION_SEND).setType(PNG).putExtra(Intent.EXTRA_STREAM, shot.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, shot.uri)
        show(screen, Intent.createChooser(send, null))
    }

    private fun show(
        screen: DeskScreen,
        intent: Intent,
    ) {
        host.pending = intent
        screen.openAndroid("shot", listOf("-n", "${context.packageName}/${DeskIntentActivity::class.java.name}"), context.getString(R.string.desk_shot), null)
    }

    private companion object {
        const val PNG = "image/png"
    }
}

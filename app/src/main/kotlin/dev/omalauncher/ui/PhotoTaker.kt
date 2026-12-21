package dev.omalauncher.ui

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import dev.omalauncher.linux.Proot
import dev.omalauncher.wayland.GuestImages
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import kotlin.concurrent.thread

class PhotoRequest {
    var waiting: ((String?) -> Unit)? = null

    var shot: File? = null
}

class PhotoTaker(
    private val activity: ComponentActivity,
    private val request: () -> PhotoRequest,
    proot: () -> Proot,
) {
    private val dir by lazy { File(proot().home, ".cache/omalauncher/widget-photos") }

    private val guestPath: (File) -> String? = { proot().guestPath(it) }

    private val gallery by lazy { GuestImages(activity, dir, guestPath, prefix = "picked") }

    private val camera = activity.registerForActivityResult(ActivityResultContracts.TakePicture()) { taken -> tookPhoto(taken) }

    private val picker = activity.registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> picked(uri) }

    fun take(
        fromGallery: Boolean,
        done: (String?) -> Unit,
    ) {
        val r = request()
        r.waiting?.invoke(null)
        r.waiting = done
        try {
            if (fromGallery) {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                return
            }
            dir.mkdirs()
            val file = File(dir, "photo-${LocalDateTime.now().format(NAME_TIME)}.jpg")
            r.shot = file
            android.util.Log.i(TAG, "camera for ${file.name}")
            camera.launch(FileProvider.getUriForFile(activity, "${activity.packageName}.files", file))
        } catch (e: android.content.ActivityNotFoundException) {
            android.util.Log.w(TAG, "no app takes ${if (fromGallery) "a pick from the gallery" else "a photo"}", e)
            r.shot?.delete()
            r.shot = null
            finish(null)
        }
    }

    private fun tookPhoto(taken: Boolean) {
        val r = request()
        val file = r.shot
        r.shot = null
        val ok = taken && file != null && file.length() > 0
        android.util.Log.i(TAG, "camera gave ${file?.name}: taken $taken, ${file?.length()} bytes, ${if (r.waiting == null) "nobody waits" else "delivering"}")
        if (!ok || r.waiting == null) file?.delete()
        finish(if (ok) file?.let(guestPath) else null)
    }

    private fun picked(uri: Uri?) {
        if (uri == null) return finish(null)
        thread(name = "widget-photo", isDaemon = true) {
            val path = gallery.save(uri)?.let(guestPath)
            activity.runOnUiThread { finish(path) }
        }
    }

    private fun finish(path: String?) {
        val r = request()
        val done = r.waiting
        r.waiting = null
        android.util.Log.i(TAG, "photo for the widget: $path")
        if (path != null) keepNewest()
        activity.lifecycleScope.launch { activity.withResumed { done?.invoke(path) } }
    }

    private fun keepNewest() {
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP)?.forEach { it.delete() }
    }

    companion object {
        const val KEEP = 20

        private const val TAG = "widgets"

        private val NAME_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    }
}

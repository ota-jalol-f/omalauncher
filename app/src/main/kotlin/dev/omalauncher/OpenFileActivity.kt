package dev.omalauncher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.content.FileProvider
import dev.omalauncher.system.AppLanguage
import dev.omalauncher.ui.KeyIndicated
import dev.omalauncher.ui.LauncherDirection
import dev.omalauncher.ui.OpenFileDialog
import dev.omalauncher.storage.mimeOf
import java.io.File

class OpenFileActivity : ComponentActivity() {
    private val runtime get() = (application as App).runtime

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        AppLanguage.applyTo(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(EXTRA_PATH)
        val file = intent.getStringExtra(EXTRA_FILE)?.let(::File)
        if (application !is App || path == null || file == null) {
            finish()
            return
        }
        setContent {
            KeyIndicated {
                LauncherDirection {
                    OpenFileDialog(
                        name = file.name,
                        onFiles = {
                            runtime.openFiles(path.substringBeforeLast('/').ifEmpty { "/" })
                            finish()
                        },
                        onAndroid = {
                            handOver(file)
                            finish()
                        },
                        onDismiss = ::finish,
                    )
                }
            }
        }
    }

    private fun handOver(file: File) {
        val uri =
            try {
                FileProvider.getUriForFile(this, "$packageName.files", file)
            } catch (e: IllegalArgumentException) {
                return Toast.makeText(this, getString(R.string.files_cant_hand_over, file.name), Toast.LENGTH_SHORT).show()
            }
        val view =
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, mimeOf(file.name) ?: "*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(view)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.files_no_app, file.name), Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val EXTRA_PATH = "path"
        private const val EXTRA_FILE = "file"

        fun intent(
            context: Context,
            path: String,
            file: File,
        ): Intent =
            Intent(context, OpenFileActivity::class.java)
                .putExtra(EXTRA_PATH, path)
                .putExtra(EXTRA_FILE, file.path)
    }
}

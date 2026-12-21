package dev.omalauncher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import dev.omalauncher.net.httpGet
import dev.omalauncher.net.openHttp
import dev.omalauncher.system.installerOf
import dev.omalauncher.system.openUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.io.IOException
import java.security.DigestOutputStream
import java.security.MessageDigest

/** An install an F-Droid client made never asks GitHub: F-Droid ships each release some days later and updates it itself. */
class LauncherUpdates(
    private val context: Context,
) {
    private val fromFdroid = installerOf(context) in FDROID_CLIENTS
    private val scope = MainScope()
    private var checkedAt = 0L

    private var release: Release? = null

    var available by mutableStateOf(false)
        private set

    var checking by mutableStateOf(false)
        private set

    var failed by mutableStateOf(false)
        private set

    var version by mutableStateOf<String?>(null)
        private set

    var progress by mutableStateOf<Int?>(null)
        private set

    var problem by mutableStateOf<String?>(null)
        private set

    init {
        updateFile().delete()
    }

    fun check(force: Boolean = false) {
        if (fromFdroid || checking) return
        if (!force && System.currentTimeMillis() - checkedAt < CHECK_EVERY) return
        checking = true
        scope.launch {
            try {
                val json = withContext(Dispatchers.IO) { String(httpGet(RELEASES)) }
                val newer = newerRelease(json, BuildConfig.VERSION_NAME)
                release = newer
                version = newer?.version
                available = newer != null
                checkedAt = System.currentTimeMillis()
            } catch (e: Exception) {
                Log.w(TAG, "checking GitHub for a release failed", e)
            } finally {
                checking = false
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun start(launcher: ActivityResultLauncher<IntentSenderRequest>) {
        val release = release ?: return
        if (release.apk == null || release.sums == null) {
            if (!context.openUrl(release.page)) Log.w(TAG, "no app opens ${release.page}")
            return
        }
        if (!context.packageManager.canRequestPackageInstalls()) {
            val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            context.startActivity(settings.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        failed = false
        problem = null
        progress = 0
        checking = true
        scope.launch {
            try {
                install(withContext(Dispatchers.IO) { download(release.apk, release.sums) })
            } catch (e: Exception) {
                Log.w(TAG, "updating to ${release.version} failed", e)
                problem = e.message ?: e.javaClass.simpleName
                progress = null
                failed = true
            } finally {
                checking = false
            }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun onResult(resultCode: Int) {}

    private fun download(
        apk: String,
        sums: String,
    ): File {
        val expected = String(httpGet(sums)).trim().substringBefore(' ').lowercase()
        val file = updateFile()
        file.parentFile?.mkdirs()
        val partial = File(file.parentFile, "${file.name}.part")
        val digest = MessageDigest.getInstance("SHA-256")
        val connection = openHttp(apk, readTimeout = 60_000)
        try {
            if (connection.responseCode != 200) throw IOException("HTTP ${connection.responseCode}")
            val total = connection.contentLengthLong
            DigestOutputStream(partial.outputStream(), digest).use { out ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        if (total > 0) progress = (done * 100 / total).toInt().coerceIn(0, 99)
                    }
                }
            }
        } catch (e: Exception) {
            partial.delete()
            throw e
        } finally {
            connection.disconnect()
        }
        val had = digest.digest().joinToString("") { "%02x".format(it) }
        if (had != expected) {
            partial.delete()
            error("the APK's SHA-256 is $had, the release says $expected")
        }
        if (!partial.renameTo(file)) {
            partial.delete()
            throw IOException("can't save the update")
        }
        return file
    }

    private fun updateFile() = File(context.cacheDir, "update/launcher.apk")

    private fun install(apk: File) {
        progress = 100
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        val intent =
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        progress = null
    }

    data class Release(
        val version: String,
        val page: String,
        val apk: String?,
        val sums: String?,
    )

    internal companion object {
        const val TAG = "LauncherUpdates"
        const val RELEASES = "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases?per_page=20"
        const val CHECK_EVERY = 60 * 60_000L


        val FDROID_CLIENTS = setOf("org.fdroid.fdroid", "org.fdroid.basic", "com.looker.droidify", "com.machiav3lli.fdroid")

        private val TAG_VERSION = Regex("""v?(\d+(?:\.\d+)*)(?:-[a-z]+\.(\d+))?""")

        /** GitHub releases also hold drafts, pre-releases and tags that aren't the app's, like mesa-zink-…; the app's are like v1.5.0 or 1.5.0-avalv.2. */
        fun newerRelease(
            json: String,
            current: String,
        ): Release? {
            val releases = JSONArray(json)
            val found =
                (0 until releases.length()).mapNotNull { i ->
                    val r = releases.getJSONObject(i)
                    if (r.optBoolean("draft") || r.optBoolean("prerelease")) return@mapNotNull null
                    val tag = r.optString("tag_name").takeIf { TAG_VERSION.matches(it) } ?: return@mapNotNull null
                    val assets = r.optJSONArray("assets") ?: JSONArray()
                    val urls = (0 until assets.length()).map { assets.getJSONObject(it) }.associate { it.optString("name") to it.optString("browser_download_url") }
                    val apk = urls.keys.firstOrNull { it.endsWith(".apk") }
                    Release(tag.removePrefix("v"), r.optString("html_url"), apk?.let(urls::get), apk?.let { urls["$it.sha256"] })
                }
            return found.filter { compareVersions(it.version, current) > 0 }.maxWithOrNull { a, b -> compareVersions(a.version, b.version) }
        }

        fun compareVersions(
            a: String,
            b: String,
        ): Int {
            val x = key(a)
            val y = key(b)
            for (i in 0 until maxOf(x.size, y.size)) {
                val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
                if (c != 0) return c
            }
            return 0
        }

        private fun key(version: String): List<Int> {
            val m = TAG_VERSION.matchEntire(version) ?: return version.split('.').map { it.toIntOrNull() ?: 0 }
            val numbers = m.groupValues[1].split('.').map { it.toInt() }
            return numbers + List((3 - numbers.size).coerceAtLeast(0)) { 0 } + (m.groupValues[2].toIntOrNull() ?: 0)
        }
    }
}

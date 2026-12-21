package dev.omalauncher.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import androidx.compose.runtime.snapshotFlow
import dev.omalauncher.voice.ModelFiles
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@MainThread
internal class ResumeDownloads(
    private val context: Context,
    private val files: () -> List<ModelFiles>,
) {
    private val main = Handler(Looper.getMainLooper())
    private val tries = mutableMapOf<ModelFiles, Int>()
    private val scope = MainScope()
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    fun start() {
        runCatching {
            connectivity?.registerDefaultNetworkCallback(
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        main.postDelayed(::resumeAll, SETTLE_MS)
                    }
                },
            )
        }.onFailure { Log.w(TAG, "can't watch the network", it) }
        scope.launch {
            snapshotFlow { files().filter { it.error != null && !it.downloading } }.collectLatest { failed ->
                if (failed.isEmpty()) return@collectLatest
                delay(SETTLE_MS)
                if (online()) failed.forEach(::resume)
            }
        }
    }

    private fun online() = connectivity?.activeNetwork != null

    private fun resumeAll() {
        if (online()) files().filter { it.error != null && !it.downloading }.forEach(::resume)
    }

    private fun resume(f: ModelFiles) {
        if (f.downloading || f.error == null) return
        if (f.downloaded(context)) {
            tries.remove(f)
            return
        }
        val n = tries[f] ?: 0
        if (n >= MAX_TRIES) return
        tries[f] = n + 1
        Log.i(TAG, "resuming a download after it broke off (try ${n + 1})")
        f.download(context)
    }

    private companion object {
        const val TAG = "downloads"
        const val SETTLE_MS = 3_000L
        const val MAX_TRIES = 8
    }
}

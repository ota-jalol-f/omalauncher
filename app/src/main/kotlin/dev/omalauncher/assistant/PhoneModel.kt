package dev.omalauncher.assistant

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.util.Log
import androidx.annotation.WorkerThread
import dev.omalauncher.voice.ModelFiles
import dev.omalauncher.voice.ModelFiles.Part
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL

internal object PhoneModel {
    const val NAME = "Qwen3.5 4B"

    private const val HF = "https://huggingface.co/unsloth"
    private const val MAIN = "Qwen3.5-4B-Q4_K_M.gguf"

    val files =
        ModelFiles(
            "phone-model",
            "phone-model",
            listOf(
                Part(MAIN, "$HF/Qwen3.5-4B-GGUF/resolve/e87f176479d0855a907a41277aca2f8ee7a09523/$MAIN", 2_740_937_888, "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4"),
            ),
            pref = "phone-model",
        )

    fun ready(context: Context) = fits(context) && files.used(context) && binary(context).canExecute()

    fun fits(context: Context) = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(it) }.totalMem >= MIN_MEMORY

    private val i8mm by lazy { runCatching { File("/proc/cpuinfo").readText().contains(" i8mm") }.getOrDefault(false) }

    private fun binary(
        context: Context,
        gpu: Boolean = false,
    ) = File(
        context.applicationInfo.nativeLibraryDir,
        when {
            gpu -> "libllama-server-gpu.so"
            i8mm -> "libllama-server.so"
            else -> "libllama-server-compat.so"
        },
    )

    class Server(
        val port: Int,
        private val process: Process,
        val gpu: Boolean,
        val started: Long,
    ) {
        @Volatile var saved = false

        val pid: Long get() = Regex("pid=(\\d+)").find(process.toString())?.groupValues?.get(1)?.toLongOrNull() ?: -1

        val alive get() = process.isAlive

        @WorkerThread
        fun stop() {
            process.destroyForcibly()
            runCatching { process.waitFor(STOP_WAIT_S, java.util.concurrent.TimeUnit.SECONDS) }
        }

        fun url(path: String) = URL("http://127.0.0.1:$port$path")
    }

    var loading by mutableStateOf(false)
        private set

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()

    @Volatile private var running: Server? = null

    @Volatile private var starting: Process? = null

    @Volatile private var stopped = false
    private var users = 0
    private val stopLater = Runnable { stopNow() }

    @MainThread
    fun acquire() {
        users++
        stopped = false
        main.removeCallbacks(stopLater)
    }

    @MainThread
    fun release() {
        users = (users - 1).coerceAtLeast(0)
        if (users == 0) main.postDelayed(stopLater, KEEP_MS)
    }

    fun status(): String {
        val s = running?.takeIf { it.alive } ?: return "model: stopped, users $users, loading $loading"
        val rss = runCatching { File("/proc/${s.pid}/status").readLines().firstOrNull { it.startsWith("VmRSS") }?.substringAfter(':')?.trim() }.getOrNull()
        return "model: ${if (s.gpu) "GPU" else "CPU"}, pid ${s.pid}, rss $rss, users $users, loading $loading"
    }

    @MainThread
    fun stopNow() {
        stopped = true
        starting?.destroyForcibly()
        val r = running
        running = null
        if (r != null) Thread({ r.stop() }, "phone-model-stop").start()
    }

    private fun gpuKey(context: Context) = "gpu-broken-" + runCatching { context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode }.getOrDefault(0)

    private fun gpuBroken(context: Context) = context.getSharedPreferences("phone-model", Context.MODE_PRIVATE).getBoolean(gpuKey(context), false)

    private fun markGpuBroken(context: Context) {
        Log.w(TAG, "the GPU build didn't come up; this version uses the CPU from now on")
        context.getSharedPreferences("phone-model", Context.MODE_PRIVATE).edit().putBoolean(gpuKey(context), true).apply()
    }

    @WorkerThread
    fun server(context: Context): Server? =
        synchronized(lock) {
            running?.takeIf { it.alive }?.let { return it }
            if (stopped) return null
            main.post { loading = true }
            try {
                val onGpu = if (gpuBroken(context)) null else start(context, gpu = true).also { if (it == null && !stopped) markGpuBroken(context) }
                val s = onGpu ?: start(context, gpu = false)
                if (stopped) {
                    s?.stop()
                    null
                } else {
                    s.also { running = it }
                }
            } finally {
                main.post { loading = false }
            }
        }

    @WorkerThread
    private fun start(
        context: Context,
        gpu: Boolean,
    ): Server? {
        if (stopped || !binary(context, gpu).canExecute()) return null
        val dir = files.dir(context)
        File(dir, "Qwen3.5-0.8B-Q4_K_M.gguf").delete()
        val slots = File(context.noBackupFilesDir, "phone-model-slots").apply { mkdirs() }
        val port = ServerSocket(0).use { it.localPort }
        val cmd =
            listOf(
                binary(context, gpu).path,
                "-m", File(dir, MAIN).path,
                "--host", "127.0.0.1",
                "--port", port.toString(),
                "--jinja",
                "-c", CONTEXT.toString(),
                "-t", THREADS.toString(),
                "-np", "1",
                "--slot-save-path", slots.path + "/",
                "--no-webui",
            ) + if (gpu) listOf("-ngl", "99") else emptyList()
        val p =
            runCatching {
                ProcessBuilder(cmd).redirectErrorStream(true).apply { if (gpu) environment()["LD_LIBRARY_PATH"] = "/system/lib64:/vendor/lib64" }.start()
            }.getOrElse {
                Log.w(TAG, "llama-server didn't start", it)
                return null
            }
        Thread({
            var n = 0
            runCatching {
                p.inputStream.bufferedReader().forEachLine {
                    if (n++ < FIRST_LINES || it.contains("error", true) || it.contains("loaded", true) || it.contains("offloaded")) Log.i(TAG, it)
                }
            }
        }, "phone-model-log")
            .apply { isDaemon = true }.start()
        starting = p
        val began = System.currentTimeMillis()
        val server = Server(port, p, gpu, began)
        val until = System.currentTimeMillis() + LOAD_MS
        while (System.currentTimeMillis() < until && p.isAlive && !stopped) {
            val ok = runCatching { (server.url("/health").openConnection() as HttpURLConnection).run { connectTimeout = 500; readTimeout = 500; responseCode == 200 } }.getOrDefault(false)
            if (ok) {
                starting = null
                restore(server)
                Log.i(TAG, "llama-server up on the ${if (gpu) "GPU" else "CPU"} in ${System.currentTimeMillis() - began} ms")
                return server
            }
            Thread.sleep(250)
        }
        starting = null
        if (!stopped) Log.w(TAG, "llama-server didn't come up" + if (gpu) " on the GPU" else "")
        p.destroyForcibly()
        runCatching { p.waitFor(STOP_WAIT_S, java.util.concurrent.TimeUnit.SECONDS) }
        return null
    }

    @WorkerThread
    private fun restore(server: Server) {
        runCatching { post(server, "/slots/0?action=restore", JSONObject().put("filename", WARM)) }.onFailure { Log.i(TAG, "no saved warm-up to restore: $it") }
    }

    @WorkerThread
    fun saveOnce(server: Server) {
        if (server.saved) return
        server.saved = true
        save(server)
    }

    @WorkerThread
    private fun save(server: Server) {
        runCatching { post(server, "/slots/0?action=save", JSONObject().put("filename", WARM)) }
            .onSuccess { Log.i(TAG, "saved the warm-up: ${it.take(200)}") }
            .onFailure { Log.w(TAG, "couldn't save the warm-up", it) }
    }

    @WorkerThread
    private fun post(
        server: Server,
        path: String,
        body: JSONObject,
    ): String {
        val c = server.url(path).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    private const val TAG = "phone-model"
    private const val THREADS = 8
    private const val LOAD_MS = 60_000L
    const val CONTEXT = 32_768
    private const val WARM = "warm.bin"
    private const val KEEP_MS = 120_000L
    private const val STOP_WAIT_S = 5L
    private const val FIRST_LINES = 25
    private const val MIN_MEMORY = 7_000_000_000L
}

package dev.omalauncher.linux

import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.WorkerThread
import dev.omalauncher.dbus.ScreenHost
import dev.omalauncher.dbus.ScreenStream
import dev.omalauncher.desk.shell.ShellLink
import org.json.JSONArray
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlin.math.roundToInt

class ScreenShare(
    private val proot: Proot,
) : ScreenHost {
    class Monitor(
        val display: Int,
        val width: Int,
        val height: Int,
        val shell: ShellLink,
    )

    var monitor: () -> Monitor? = { null }

    var ask: (app: String, answer: (Boolean) -> Unit) -> Unit = { _, answer -> answer(false) }

    var sharing: (Boolean) -> Unit = {}

    var ended: (session: String) -> Unit = {}

    private class Running(
        val monitor: Monitor,
        val process: Process,
        val reader: ImageReader,
        val worker: HandlerThread,
        var mirror: Int = -1,
    )

    private val running = ConcurrentHashMap<String, Running>()
    private var allowedApp: String? = null
    private var allowedAt = 0L
    private val main = Handler(Looper.getMainLooper())

    override fun share(
        session: String,
        app: String,
        answer: (ScreenStream?) -> Unit,
    ) {
        main.post {
            val start = { thread(name = "screen-share") { answer(runCatching { begin(session) }.onFailure { Log.w(TAG, "can't share the screen", it) }.getOrNull()) } }
            if (app == allowedApp && SystemClock.uptimeMillis() - allowedAt < ALLOWED_MS) {
                start()
                return@post
            }
            ask(app) { yes ->
                if (!yes) return@ask answer(null)
                allowedApp = app
                allowedAt = SystemClock.uptimeMillis()
                start()
            }
        }
    }

    fun stopAll() =
        running.keys.toList().forEach {
            stop(it)
            ended(it)
        }

    override fun stop(session: String) {
        val r = running.remove(session) ?: return
        if (r.mirror >= 0) r.monitor.shell.release(r.mirror)
        r.reader.close()
        r.worker.quitSafely()
        r.process.destroy()
        if (running.isEmpty()) main.post { sharing(false) }
    }

    @WorkerThread
    private fun begin(session: String): ScreenStream? {
        val m = monitor() ?: return null
        val scale = minOf(1f, LONGEST.toFloat() / maxOf(m.width, m.height))
        val width = (m.width * scale / 2).roundToInt() * 2
        val height = (m.height * scale / 2).roundToInt() * 2
        val name = "omalauncher-screen-${session.substringAfterLast('/')}"
        val frame = width * height * 4
        val process =
            proot.process(
                "exec gst-launch-1.0 -q fdsrc fd=0 blocksize=$frame ! rawvideoparse width=$width height=$height format=rgba framerate=$FPS/1 " +
                    "! pipewiresink mode=provide stream-properties=\"props,media.class=Video/Source,node.name=$name,node.description=Desk\"",
            ).redirectErrorStream(true).start()
        thread(name = "screen-share-log", isDaemon = true) {
            runCatching { process.inputStream.bufferedReader().forEachLine { Log.i(TAG, it) } }
            if (running[session]?.process === process) {
                stop(session)
                ended(session)
            }
        }
        val worker = HandlerThread("screen-frames").apply { start() }
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        val r = Running(m, process, reader, worker)
        running[session] = r
        feed(reader, process.outputStream, worker, width, height)
        r.mirror = m.shell.mirror(reader.surface, width, height, m.display)
        if (r.mirror < 0) {
            stop(session)
            return null
        }
        val node = nodeNamed(name) ?: run {
            stop(session)
            return null
        }
        main.post { sharing(true) }
        Log.i(TAG, "sharing display ${m.display} as node $node, ${width}x$height")
        return ScreenStream(node, width, height)
    }

    private fun feed(
        reader: ImageReader,
        out: OutputStream,
        worker: HandlerThread,
        width: Int,
        height: Int,
    ) {
        val frame = ByteArray(width * height * 4)
        var last = 0L
        reader.setOnImageAvailableListener({ r ->
            val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            image.use {
                val now = SystemClock.uptimeMillis()
                if (now - last < 1000L / FPS) return@use
                last = now
                val plane = it.planes[0]
                val buffer = plane.buffer
                val row = width * 4
                for (y in 0 until height) {
                    buffer.position(y * plane.rowStride)
                    buffer.get(frame, y * row, row)
                }
                runCatching { out.write(frame) }
            }
        }, Handler(worker.looper))
    }

    @WorkerThread
    private fun nodeNamed(name: String): Int? {
        repeat(NODE_TRIES) {
            val dump = StringBuilder()
            runCatching { proot.run("pw-dump") { dump.appendLine(it) } }
            val found =
                runCatching {
                    val all = JSONArray(dump.toString())
                    (0 until all.length()).map(all::getJSONObject).firstOrNull { it.optJSONObject("info")?.optJSONObject("props")?.optString("node.name") == name }?.getInt("id")
                }.getOrNull()
            if (found != null) return found
            Thread.sleep(NODE_WAIT_MS)
        }
        return null
    }

    private companion object {
        const val TAG = "screen-share"
        const val FPS = 15
        const val LONGEST = 1920
        const val NODE_TRIES = 25
        const val NODE_WAIT_MS = 200L
        const val ALLOWED_MS = 60_000L
    }
}

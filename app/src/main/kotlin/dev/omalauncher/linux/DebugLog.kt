package dev.omalauncher.linux

import android.content.Context
import android.os.Process
import android.util.Log
import dev.omalauncher.hearing.Tuning
import java.io.File

object DebugLog {
    private var logcat: java.lang.Process? = null

    private var dir: File? = null

    val on get() = Tuning.LOG_ALL.int == 1

    fun words(
        tag: String,
        message: () -> String,
    ) {
        if (on) Log.i(tag, message())
    }

    @Synchronized
    fun sync(context: Context) {
        val d = File(context.filesDir, "debug-log").also { dir = it }
        if (!on) {
            logcat?.destroy()
            logcat = null
            return
        }
        if (logcat?.isAlive == true) return
        d.mkdirs()
        logcat =
            runCatching {
                ProcessBuilder("logcat", "-v", "threadtime", "--pid=${Process.myPid()}", "-f", File(d, FILE).path, "-r", "$ROTATE_KB", "-n", "$FILES")
                    .redirectErrorStream(true)
                    .start()
            }.onFailure { Log.w(TAG, "can't keep a log", it) }.getOrNull()
    }

    @Synchronized
    fun tail(lines: Int): String {
        val d = dir ?: return "no log yet"
        val files = (FILES downTo 1).map { File(d, "$FILE.$it") } + File(d, FILE)
        val all = ArrayDeque<String>()
        for (f in files) {
            if (!f.exists()) continue
            f.forEachLine {
                all.addLast(it)
                if (all.size > lines) all.removeFirst()
            }
        }
        return all.joinToString("\n")
    }

    @Synchronized
    fun clear(context: Context): String {
        logcat?.destroy()
        logcat = null
        dir?.listFiles()?.forEach(File::delete)
        sync(context)
        return "cleared"
    }

    private const val FILE = "app.log"

    private const val ROTATE_KB = 4096

    private const val FILES = 8

    private const val TAG = "debuglog"
}

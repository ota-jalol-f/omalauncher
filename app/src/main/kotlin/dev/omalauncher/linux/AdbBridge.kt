package dev.omalauncher.linux

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import dev.omalauncher.App
import dev.omalauncher.assistant.Permission
import dev.omalauncher.assistant.PhoneModel
import dev.omalauncher.hearing.Tuning
import dev.omalauncher.storage.LauncherData
import dev.omalauncher.translation.Translation
import java.io.File
import kotlinx.coroutines.runBlocking

class AdbBridge : ContentProvider() {
    private val runtime by lazy { runBlocking(kotlinx.coroutines.Dispatchers.Main) { (context!!.applicationContext as App).runtime } }

    private val shell by lazy { GuestShell(runtime.proot) }

    override fun call(
        method: String,
        arg: String?,
        extras: Bundle?,
    ): Bundle {
        val caller = Binder.getCallingUid()
        if (caller != ADB_SHELL_UID) throw SecurityException("only adb may call this, not uid $caller")
        if (method == dev.omalauncher.desk.shell.DeskProtocol.METHOD_ATTACH) return deskShell(extras)
        if (method == "desk") return desk(arg)
        if (method == "tune") return tune(arg)
        if (method == "translation") return translation(arg)
        if (method == "log") return log(arg)
        if (method == "hear") return hear(arg)
        if (method == "record") return record(arg)
        if (method == "assistant") return assistant(arg)
        if (method == "engine") return engine(arg)
        if (method == "user") return Bundle().apply {
            val name = arg?.takeIf(LinuxAccount::valid)
            LauncherData.prefs(context!!).edit().apply { if (name == null) remove(LinuxAccount.CHOSEN_NAME) else putString(LinuxAccount.CHOSEN_NAME, name) }.apply()
            putInt("code", 0)
            putString("out", "next install's user: ${name ?: "from the phone's name"}")
        }
        if (method != "exec") throw IllegalArgumentException("unknown method $method; use exec with the command as the argument, tune, translation, log, hear, record, assistant, engine or desk")
        val command = requireNotNull(arg) { "exec needs the command as its argument" }
        val timeout = (extras?.getString("timeout")?.toIntOrNull() ?: DEFAULT_TIMEOUT_S).coerceIn(1, MAX_TIMEOUT_S)
        Log.i(TAG, "exec from adb, up to ${timeout}s")
        val result = runBlocking { shell.run(command, timeout, retry = false) }
        return Bundle().apply {
            putInt("code", result.code)
            putString("out", result.out)
            putString("err", result.err)
        }
    }

    override fun openFile(
        uri: Uri,
        mode: String,
    ): ParcelFileDescriptor {
        val caller = Binder.getCallingUid()
        if (caller != ADB_SHELL_UID) throw SecurityException("only adb may open files here, not uid $caller")
        val file = runtime.proot.hostFile(requireNotNull(uri.path) { "the path in Linux goes after the authority" })
        if ('w' in mode) file.parentFile?.mkdirs()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    private fun deskShell(extras: Bundle?): Bundle {
        val binder = requireNotNull(extras?.getBinder(dev.omalauncher.desk.shell.DeskProtocol.EXTRA_SHELL)) { "no shell binder" }
        val r = runtime
        val token = runBlocking(kotlinx.coroutines.Dispatchers.Main) { r.desk.attachShell(binder) }
        return Bundle().apply { putBinder(dev.omalauncher.desk.shell.DeskProtocol.EXTRA_APP, token) }
    }

    private fun desk(arg: String?): Bundle {
        val r = runtime
        val out = runBlocking(kotlinx.coroutines.Dispatchers.Main) { r.desk.command(arg) }
        return Bundle().apply {
            putInt("code", 0)
            putString("out", out)
        }
    }

    private fun engine(arg: String?): Bundle {
        val r = runtime
        val out =
            runBlocking(kotlinx.coroutines.Dispatchers.Main) {
                when (arg) {
                    null, "state" -> {}
                    "burrow" -> r.switchEngine(true)
                    "proot" -> r.switchEngine(false)
                    else -> throw IllegalArgumentException("engine: state, burrow or proot")
                }
                "${if (r.proot.burrow) "burrow" else "proot"}, offered ${r.proot.burrowOffered}, switching ${r.switchingEngine}, running ${r.linuxRunning}, failed ${r.proot.engineFailed}"
            }
        return Bundle().apply {
            putInt("code", 0)
            putString("out", out)
        }
    }

    private fun assistant(arg: String?): Bundle {
        val (verb, rest) = (arg ?: "state").trim().split(" ", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val r = runtime
        val out =
            runBlocking(kotlinx.coroutines.Dispatchers.Main) {
                val a = r.assistant
                when (verb) {
                    "state" -> {}
                    "open" -> {
                        a.opened(null)
                        a.warm()
                    }
                    "hide" -> a.hidden()
                    "new" -> a.newConversation()
                    "say" -> a.send(rest)
                    "heard" -> a.heardPhrase(rest)
                    "permission" -> a.choosePermission(Permission.valueOf(rest))
                    "offline" -> a.pretendOffline = rest == "on"
                    "stop" -> a.stopAgent()
                    "stop-model" -> PhoneModel.stopNow()
                    "compact" -> a.debugCompact()
                    "conversations" -> return@runBlocking a.debugConversations()
                    "delete-titled" -> a.debugDelete(rest)
                    else -> throw IllegalArgumentException("assistant: state, open, hide, new, say <text>, heard <text>, permission <Ask|Auto|Bypass>, offline <on|off>, stop or stop-model")
                }
                a.debugState()
            }
        return Bundle().apply {
            putInt("code", 0)
            putString("out", out)
        }
    }

    private fun translation(arg: String?): Bundle {
        val context = context!!.applicationContext
        val out =
            when {
                arg.isNullOrBlank() -> Translation.packs.joinToString("\n") { "${it.language}: ${if (it.ready(context)) "downloaded" else if (it.files.downloading) "downloading ${it.files.done}/${it.files.size}" else "not downloaded"}${it.files.error?.let { e -> ", $e" } ?: ""}" }
                arg.startsWith("download ") -> {
                    val code = arg.removePrefix("download ").trim()
                    val pack = Translation.packs.firstOrNull { it.language == code } ?: throw IllegalArgumentException("no pack $code")
                    android.os.Handler(android.os.Looper.getMainLooper()).post { pack.files.download(context) }
                    "downloading $code"
                }
                arg.startsWith("delete ") -> {
                    val code = arg.removePrefix("delete ").trim()
                    val pack = Translation.packs.firstOrNull { it.language == code } ?: throw IllegalArgumentException("no pack $code")
                    android.os.Handler(android.os.Looper.getMainLooper()).post { pack.files.delete(context) }
                    "deleting $code"
                }
                else -> {
                    val (pair, text) = arg.split(" ", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                    val (from, to) = pair.split(">").let { it[0] to it[1] }
                    val r = Translation.translate(context, text, Translation.code(from), Translation.code(to))
                    "${r.ms}ms: ${r.text}"
                }
            }
        return Bundle().apply {
            putInt("code", 0)
            putString("out", out)
        }
    }

    private fun hear(arg: String?): Bundle {
        val wav = runtime.proot.hostFile(requireNotNull(arg) { "hear needs a 16 kHz mono 16-bit WAV's path in Linux" }).readBytes()
        val buf = java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var at = 12
        while (at + 8 <= wav.size && String(wav, at, 4) != "data") at += 8 + buf.getInt(at + 4)
        require(at + 8 <= wav.size) { "no data in that WAV" }
        val start = at + 8
        val count = minOf(buf.getInt(at + 4), wav.size - start) / 2
        val samples = FloatArray(count) { buf.getShort(start + it * 2) / 32768f }
        runtime.mic.replay(samples)
        return Bundle().apply {
            putInt("code", 0)
            putString("out", "the microphone hears ${count / 16000.0}s of $arg instead")
        }
    }

    private fun record(arg: String?): Bundle {
        val out =
            when {
                arg == "start" -> {
                    val mic = runtime.mic
                    synchronized(Recording) {
                        Recording.pcm.reset()
                        Recording.open?.close()
                        Recording.open = runBlocking(kotlinx.coroutines.Dispatchers.Main) {
                            mic.listen({ frame ->
                                synchronized(Recording) {
                                    for (x in frame) {
                                        val v = (x.coerceIn(-1f, 1f) * 32767).toInt()
                                        Recording.pcm.write(v and 0xff)
                                        Recording.pcm.write((v shr 8) and 0xff)
                                    }
                                }
                            }, failed = { Log.w(TAG, "recording failed: $it") })
                        }
                    }
                    "recording what the launcher hears"
                }
                arg != null && arg.startsWith("stop ") -> {
                    val path = arg.removePrefix("stop ").trim()
                    val pcm =
                        synchronized(Recording) {
                            Recording.open?.close()
                            Recording.open = null
                            Recording.pcm.toByteArray().also { Recording.pcm.reset() }
                        }
                    val head = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    head.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
                        .putInt(16000).putInt(32000).putShort(2).putShort(16).put("data".toByteArray()).putInt(pcm.size)
                    runtime.proot.hostFile(path).apply { parentFile?.mkdirs() }.writeBytes(head.array() + pcm)
                    "saved ${pcm.size / 32000.0}s to $path"
                }
                else -> throw IllegalArgumentException("record start, then record stop <path in Linux>")
            }
        return Bundle().apply {
            putInt("code", 0)
            putString("out", out)
        }
    }

    private object Recording {
        val pcm = java.io.ByteArrayOutputStream()
        var open: AutoCloseable? = null
    }

    private fun log(arg: String?): Bundle {
        val out =
            when {
                arg == "clear" -> DebugLog.clear(context!!.applicationContext)
                else -> DebugLog.tail(arg?.trim()?.toIntOrNull() ?: DEFAULT_LOG_LINES)
            }
        return Bundle().apply {
            putInt("code", 0)
            putString("out", out)
        }
    }

    private fun tune(arg: String?): Bundle {
        val out =
            when {
                arg.isNullOrBlank() -> Tuning.describe()
                arg == "reset" -> Tuning.reset().let { Tuning.describe() }
                "=" in arg -> Tuning.set(arg.substringBefore('=').trim(), arg.substringAfter('=').trim())
                else -> Tuning.set(arg.trim(), null)
            }
        Log.i(TAG, "tune ${arg ?: ""}")
        DebugLog.sync(context!!.applicationContext)
        return Bundle().apply {
            putInt("code", 0)
            putString("out", out)
        }
    }

    override fun onCreate(): Boolean {
        Tuning.load(File(context!!.filesDir, "hearing-tuning.properties"))
        DebugLog.sync(context!!.applicationContext)
        return true
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ) = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ) = 0

    companion object {
        const val ADB_SHELL_UID = 2000

        private const val DEFAULT_TIMEOUT_S = 60

        private const val MAX_TIMEOUT_S = 600

        private const val DEFAULT_LOG_LINES = 400

        private const val TAG = "AdbBridge"
    }
}

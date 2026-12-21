package dev.omalauncher.desk.shell

import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.annotation.WorkerThread
import java.io.InputStream

class ShellLink {
    var onPower: () -> Unit = {}
    var onHardwareKey: (device: Int, code: Int, value: Int) -> Unit = { _, _, _ -> }
    var onMouse: (dx: Int, dy: Int, wheel: Int, sideways: Int, buttons: Int) -> Unit = { _, _, _, _, _ -> }

    val token =
        object : Binder() {
            override fun onTransact(
                code: Int,
                data: Parcel,
                reply: Parcel?,
                flags: Int,
            ): Boolean {
                when (code) {
                    DeskProtocol.EVENT_POWER_PRESSED -> main.post { onPower() }
                    DeskProtocol.EVENT_HARDWARE_KEY -> {
                        val device = data.readInt()
                        val key = data.readInt()
                        val value = data.readInt()
                        main.post { onHardwareKey(device, key, value) }
                    }
                    DeskProtocol.EVENT_MOUSE -> onMouse(data.readInt(), data.readInt(), data.readInt(), data.readInt(), data.readInt())
                    else -> return super.onTransact(code, data, reply, flags)
                }
                return true
            }
        }
    private val main = Handler(Looper.getMainLooper())
    private val listeners = ArrayList<() -> Unit>()

    @Volatile private var shell: IBinder? = null

    val up get() = shell?.isBinderAlive == true

    fun listen(listener: () -> Unit) = synchronized(listeners) { listeners += listener }

    fun unlisten(listener: () -> Unit) = synchronized(listeners) { listeners -= listener }

    private fun changed() {
        val all = synchronized(listeners) { listeners.toList() }
        main.post { all.forEach { it() } }
    }

    fun attach(binder: IBinder) {
        if (shell === binder) return
        shell = binder
        runCatching {
            binder.linkToDeath({
                if (shell === binder) shell = null
                changed()
            }, 0)
        }.onFailure { shell = null }
        changed()
    }

    private inline fun <T> call(
        code: Int,
        oneway: Boolean,
        write: (Parcel) -> Unit,
        read: (Parcel) -> T,
    ): T? {
        val binder = shell ?: return null
        val data = Parcel.obtain()
        val reply = if (oneway) null else Parcel.obtain()
        return try {
            write(data)
            binder.transact(code, data, reply, if (oneway) IBinder.FLAG_ONEWAY else 0)
            if (reply == null) null else read(reply)
        } catch (e: Exception) {
            null
        } finally {
            data.recycle()
            reply?.recycle()
        }
    }

    private fun send(
        code: Int,
        write: (Parcel) -> Unit,
    ) {
        call(code, true, write) { }
    }

    fun create(
        surface: Surface,
        width: Int,
        height: Int,
        dpi: Int,
    ): Int =
        call(DeskProtocol.CREATE, false, {
            surface.writeToParcel(it, 0)
            it.writeInt(width)
            it.writeInt(height)
            it.writeInt(dpi)
        }) { it.readInt() } ?: -1

    fun mirror(
        surface: Surface,
        width: Int,
        height: Int,
        source: Int,
    ): Int =
        call(DeskProtocol.MIRROR, false, {
            surface.writeToParcel(it, 0)
            it.writeInt(width)
            it.writeInt(height)
            it.writeInt(source)
        }) { it.readInt() } ?: -1

    fun surface(
        display: Int,
        surface: Surface?,
    ) = send(DeskProtocol.SURFACE) {
        it.writeInt(display)
        if (surface == null) {
            it.writeInt(0)
        } else {
            it.writeInt(1)
            surface.writeToParcel(it, 0)
        }
    }

    fun resize(
        display: Int,
        width: Int,
        height: Int,
        dpi: Int,
    ) = send(DeskProtocol.RESIZE) {
        it.writeInt(display)
        it.writeInt(width)
        it.writeInt(height)
        it.writeInt(dpi)
    }

    fun focusDisplay(display: Int) = send(DeskProtocol.FOCUS_DISPLAY) { it.writeInt(display) }

    fun focusTask(task: Int) = send(DeskProtocol.FOCUS_TASK) { it.writeInt(task) }

    fun holdKeyboards(on: Boolean) = send(DeskProtocol.KEYBOARDS) { it.writeInt(if (on) 1 else 0) }

    @WorkerThread
    fun <T> screenshot(
        display: Int,
        read: (InputStream) -> T?,
    ): T? {
        if (!up) return null
        val (from, to) = ParcelFileDescriptor.createPipe()
        to.use { end ->
            send(DeskProtocol.SCREENSHOT) {
                it.writeInt(display)
                it.writeFileDescriptor(end.fileDescriptor)
            }
        }
        return ParcelFileDescriptor.AutoCloseInputStream(from).use(read)
    }

    fun release(display: Int) = send(DeskProtocol.RELEASE) { it.writeInt(display) }

    @WorkerThread
    fun launch(
        display: Int,
        args: List<String>,
    ): String =
        call(DeskProtocol.LAUNCH, false, {
            it.writeInt(display)
            it.writeStringArray(args.toTypedArray())
        }) { it.readString() }.orEmpty()

    fun event(
        display: Int,
        event: InputEvent,
    ) = send(if (event is MotionEvent) DeskProtocol.MOTION else DeskProtocol.KEY) {
        it.writeInt(display)
        when (event) {
            is MotionEvent -> event.writeToParcel(it, 0)
            is KeyEvent -> event.writeToParcel(it, 0)
        }
    }

    @WorkerThread
    fun audio(device: Int) = call(DeskProtocol.AUDIO_SET, false, { it.writeInt(device) }) { it.readInt() == 1 } == true

    fun microphone(device: Int) = send(DeskProtocol.MICROPHONE) { it.writeInt(device) }

    fun nextLanguage() = send(DeskProtocol.LANGUAGE) { }

    class Preferred(
        val type: Int,
        val address: String,
    )

    fun preferredAudio(): Preferred? =
        call(DeskProtocol.AUDIO_GET, false, { }) { Preferred(it.readInt(), it.readString().orEmpty()) }?.takeIf { it.type >= 0 }

    @WorkerThread
    fun powerKey(
        hold: Boolean,
        before: String?,
    ) = call(DeskProtocol.POWER_KEY, false, {
        it.writeInt(if (hold) 1 else 0)
        it.writeString(before)
    }) { it.readInt() == 1 } == true

    @WorkerThread
    fun sleep() = call(DeskProtocol.SLEEP, false, { }) { it.readInt() == 1 } == true

    class Tasks(
        val count: Int,
        val top: String,
        val label: String,
    )

    @WorkerThread
    fun tasks(display: Int): Tasks? = call(DeskProtocol.TASKS, false, { it.writeInt(display) }) { Tasks(it.readInt(), it.readString().orEmpty(), it.readString().orEmpty()) }

    @WorkerThread
    fun displaySize(
        display: Int,
        width: Int,
        height: Int,
    ) = call(DeskProtocol.DISPLAY_SIZE, false, {
        it.writeInt(display)
        it.writeInt(width)
        it.writeInt(height)
    }) { it.readString() }

    @WorkerThread
    fun displayDensity(
        display: Int,
        dpi: Int,
    ) = call(DeskProtocol.DISPLAY_DENSITY, false, {
        it.writeInt(display)
        it.writeInt(dpi)
    }) { it.readString() }

    @WorkerThread
    fun setting(
        namespace: String,
        key: String,
    ) = call(DeskProtocol.SETTING_GET, false, {
        it.writeString(namespace)
        it.writeString(key)
    }) { it.readString() }?.takeUnless { it == "null" }

    @WorkerThread
    fun putSetting(
        namespace: String,
        key: String,
        value: String?,
    ) = call(DeskProtocol.SETTING_PUT, false, {
        it.writeString(namespace)
        it.writeString(key)
        it.writeString(value)
    }) { it.readString() }

    @WorkerThread
    fun grant(permission: String) = call(DeskProtocol.GRANT, false, { it.writeString(permission) }) { it.readString() }

    class Entry(
        val name: String,
        val directory: Boolean,
        val size: Long,
        val modified: Long,
    )

    @WorkerThread
    fun list(path: String): List<Entry>? =
        call(DeskProtocol.LIST, false, { it.writeString(path) }) { p ->
            val n = p.readInt()
            if (n < 0) null else List(n) { Entry(p.readString().orEmpty(), p.readInt() == 1, p.readLong(), p.readLong()) }
        }

    @WorkerThread
    fun fileOp(
        op: Int,
        path: String,
        other: String? = null,
    ) = call(DeskProtocol.FILE_OP, false, {
        it.writeInt(op)
        it.writeString(path)
        it.writeString(other)
    }) { it.readInt() == 1 } == true

    @WorkerThread
    fun mediaUri(path: String) = call(DeskProtocol.MEDIA_URI, false, { it.writeString(path) }) { it.readString() }?.takeIf { it.isNotEmpty() }

    fun exit() = send(DeskProtocol.EXIT) { }

    companion object {
        fun command(
            apk: String,
            authority: String,
            pkg: String,
        ) = "CLASSPATH=$apk setsid app_process / ${DeskProtocol.SHELL_CLASS} $authority $pkg"
    }
}

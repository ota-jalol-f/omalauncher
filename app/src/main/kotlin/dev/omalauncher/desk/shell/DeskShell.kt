package dev.omalauncher.desk.shell

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.annotation.RequiresApi
import java.lang.reflect.Method

@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi", "SoonBlockedPrivateApi", "WrongConstant")
@RequiresApi(Build.VERSION_CODES.S)
object DeskShell {
    private const val SHELL_UID = 2000
    private val SYSTEM_KEYS =
        mapOf(
            113 to KeyEvent.KEYCODE_VOLUME_MUTE,
            114 to KeyEvent.KEYCODE_VOLUME_DOWN,
            115 to KeyEvent.KEYCODE_VOLUME_UP,
            163 to KeyEvent.KEYCODE_MEDIA_NEXT,
            164 to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            165 to KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            166 to KeyEvent.KEYCODE_MEDIA_STOP,
            224 to KeyEvent.KEYCODE_BRIGHTNESS_DOWN,
            225 to KeyEvent.KEYCODE_BRIGHTNESS_UP,
        )
    private const val SHELL_PACKAGE = "com.android.shell"

    private lateinit var authority: String
    private lateinit var appPackage: String
    private lateinit var displays: DisplayManager
    private lateinit var audio: AudioManager
    private lateinit var input: Any
    private lateinit var inject: Method
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val microphones by lazy { Microphones(audio, handler, ::log) }
    private val hardwareKeys by lazy { HardwareKeys(appLibraries(), handler, ::log, ::hardwareKey) }
    private val hardwareMice by lazy { HardwareMice({ hardwareKeys.ready }, ::log, ::mouseMoved) }
    private val setDisplay: Method = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    private val virtual = HashMap<Int, VirtualDisplay>()
    private val imePolicies = HashSet<Int>()

    @Volatile private var app: IBinder? = null


    @Volatile private var powerHeld = false
    private var powerBefore: String? = null
    private var powerWatched = false
    private var mediaStrategy: Any? = null

    private fun log(text: String) = println("${SystemClock.uptimeMillis()} $text")

    @JvmStatic
    fun main(args: Array<String>) {
        authority = args.getOrNull(0) ?: error("authority")
        appPackage = args.getOrNull(1) ?: authority.substringBeforeLast('.')
        if (anotherRunning()) {
            log("another desk shell is running")
            return
        }
        Looper.prepareMainLooper()
        val context = shellContext()
        displays = DisplayManager::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }.newInstance(context)
        audio = context.getSystemService(AudioManager::class.java)
        val global =
            runCatching { Class.forName("android.hardware.input.InputManagerGlobal") }
                .getOrElse { Class.forName("android.hardware.input.InputManager") }
        input = global.getMethod("getInstance").invoke(null)!!
        inject = global.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        val self =
            object : Binder() {
                override fun onTransact(
                    code: Int,
                    data: Parcel,
                    reply: Parcel?,
                    flags: Int,
                ): Boolean {
                    if (code !in DeskProtocol.CREATE..DeskProtocol.LAST) return super.onTransact(code, data, reply, flags)
                    runCatching { handle(code, data, reply) }.onFailure {
                        log("call $code: $it")
                        reply?.writeInt(-1)
                    }
                    return true
                }
            }
        log("desk shell ${android.os.Process.myPid()} for $appPackage")
        Thread {
            while (true) {
                if (app?.isBinderAlive != true) announce(self)
                SystemClock.sleep(1000)
            }
        }.apply { isDaemon = true }.start()
        Looper.loop()
    }

    private fun anotherRunning(): Boolean {
        val self = android.os.Process.myPid().toString()
        return java.io.File("/proc").listFiles().orEmpty().any { dir ->
            dir.name != self && dir.name.all(Char::isDigit) &&
                runCatching { java.io.File(dir, "cmdline").readBytes().decodeToString() }.getOrDefault("").let { it.contains(DeskProtocol.SHELL_CLASS) && it.startsWith("app_process") }
        }
    }

    private fun shellContext(): Context {
        val threadClass = Class.forName("android.app.ActivityThread")
        val thread = threadClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
        threadClass.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, thread)
        threadClass.getDeclaredField("mSystemThread").apply { isAccessible = true }.setBoolean(thread, true)
        val system = threadClass.getDeclaredMethod("getSystemContext").invoke(thread) as Context
        return object : ContextWrapper(system) {
            override fun getPackageName() = SHELL_PACKAGE

            override fun getOpPackageName() = SHELL_PACKAGE

            override fun getAttributionSource(): AttributionSource = AttributionSource.Builder(SHELL_UID).setPackageName(SHELL_PACKAGE).build()

            override fun getApplicationContext() = this
        }
    }

    private fun run(vararg command: String): String =
        runCatching {
            val process = ProcessBuilder(*command).redirectErrorStream(true).start()
            val out = process.inputStream.readBytes().decodeToString().trim()
            process.waitFor()
            out
        }.getOrElse { it.toString() }

    private fun send(
        event: InputEvent,
        display: Int,
    ) {
        setDisplay.invoke(event, display)
        inject.invoke(input, event, 0)
    }

    private fun display(id: Int) = synchronized(virtual) { virtual[id] }

    private fun handle(
        code: Int,
        data: Parcel,
        reply: Parcel?,
    ) {
        when (code) {
            DeskProtocol.CREATE -> {
                val surface = Surface.CREATOR.createFromParcel(data)
                val width = data.readInt()
                val height = data.readInt()
                val dpi = data.readInt()
                val vd = displays.createVirtualDisplay("oma-desk", width, height, dpi, surface, DeskProtocol.DISPLAY_FLAGS)
                val id = vd.display.displayId
                synchronized(virtual) { virtual[id] = vd }
                setImePolicy(id)
                log("create $id ${width}x$height $dpi")
                reply?.writeInt(id)
            }
            DeskProtocol.MIRROR -> {
                val surface = Surface.CREATOR.createFromParcel(data)
                val width = data.readInt()
                val height = data.readInt()
                val source = data.readInt()
                val make = DisplayManager::class.java.getMethod("createVirtualDisplay", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Surface::class.java)
                val vd = make.invoke(null, "oma-share", width, height, source, surface) as VirtualDisplay
                val id = vd.display.displayId
                synchronized(virtual) { virtual[id] = vd }
                log("mirror $source into $id ${width}x$height")
                reply?.writeInt(id)
            }
            DeskProtocol.SURFACE -> {
                val id = data.readInt()
                val surface = if (data.readInt() == 1) Surface.CREATOR.createFromParcel(data) else null
                display(id)?.surface = surface
            }
            DeskProtocol.RESIZE -> {
                val id = data.readInt()
                val width = data.readInt()
                val height = data.readInt()
                val dpi = data.readInt()
                display(id)?.resize(width, height, dpi)
                log("resize $id ${width}x$height $dpi")
            }
            DeskProtocol.RELEASE -> {
                val id = data.readInt()
                synchronized(virtual) { virtual.remove(id) }?.release()
                imePolicies -= id
                log("release $id")
            }
            DeskProtocol.LAUNCH -> {
                val id = data.readInt()
                val args = data.createStringArray().orEmpty()
                val out = run("am", "start", "--display", id.toString(), "-f", "0x18000000", *args)
                log("launch on $id: ${out.replace('\n', ' ')}")
                reply?.writeString(out)
            }
            DeskProtocol.MOTION -> {
                val id = data.readInt()
                send(MotionEvent.CREATOR.createFromParcel(data), id)
            }
            DeskProtocol.KEY -> {
                val id = data.readInt()
                val event = KeyEvent.CREATOR.createFromParcel(data)
                if (!hardwareKeys.pass(event)) send(event, id)
            }
            DeskProtocol.POWER_KEY -> {
                val hold = data.readInt() == 1
                val before = data.readString()
                if (hold) holdPower(before) else releasePower()
                reply?.writeInt(1)
            }
            DeskProtocol.SLEEP -> {
                run("input", "keyevent", "KEYCODE_SLEEP")
                log("sleep")
                reply?.writeInt(1)
            }
            DeskProtocol.PING -> reply?.writeInt(android.os.Process.myPid())
            DeskProtocol.EXIT -> {
                cleanUp()
                System.exit(0)
            }
            DeskProtocol.AUDIO_SET -> reply?.writeInt(if (setAudio(data.readInt())) 1 else 0)
            DeskProtocol.AUDIO_GET -> writeAudio(reply)
            DeskProtocol.FOCUS_DISPLAY -> focus("focusTopTask", data.readInt())
            DeskProtocol.FOCUS_TASK -> focus("setFocusedTask", data.readInt())
            DeskProtocol.SCREENSHOT -> {
                val id = data.readInt()
                data.readFileDescriptor()?.let { Screenshot.write(displays, id, it) }
            }
            DeskProtocol.KEYBOARDS -> {
                val on = data.readInt() == 1
                hardwareKeys.hold(on)
                hardwareMice.hold(on)
            }
            DeskProtocol.MICROPHONE -> {
                val device = data.readInt()
                handler.post { microphones.use(device) }
            }
            DeskProtocol.LANGUAGE -> nextLanguage()
            DeskProtocol.TASKS -> writeTasks(data.readInt(), reply)
            DeskProtocol.DISPLAY_SIZE -> {
                val id = data.readInt()
                val width = data.readInt()
                val height = data.readInt()
                val out = if (width <= 0) run("wm", "size", "reset", "-d", id.toString()) else run("wm", "size", "${width}x$height", "-d", id.toString())
                reply?.writeString(out)
            }
            DeskProtocol.DISPLAY_DENSITY -> {
                val id = data.readInt()
                val dpi = data.readInt()
                val out = if (dpi <= 0) run("wm", "density", "reset", "-d", id.toString()) else run("wm", "density", dpi.toString(), "-d", id.toString())
                reply?.writeString(out)
            }
            DeskProtocol.SETTING_GET -> {
                val namespace = data.readString().orEmpty()
                val key = data.readString().orEmpty()
                reply?.writeString(run("settings", "get", namespace, key))
            }
            DeskProtocol.SETTING_PUT -> {
                val namespace = data.readString().orEmpty()
                val key = data.readString().orEmpty()
                val value = data.readString()
                val out = if (value == null) run("settings", "delete", namespace, key) else run("settings", "put", namespace, key, value)
                reply?.writeString(out)
            }
            DeskProtocol.LIST -> {
                val dir = java.io.File(data.readString().orEmpty())
                val entries = dir.listFiles()?.filter { !it.name.startsWith(".") }.orEmpty()
                reply?.writeInt(entries.size)
                for (f in entries) {
                    reply?.writeString(f.name)
                    reply?.writeInt(if (f.isDirectory) 1 else 0)
                    reply?.writeLong(if (f.isDirectory) (f.list()?.size ?: 0).toLong() else f.length())
                    reply?.writeLong(f.lastModified())
                }
            }
            DeskProtocol.FILE_OP -> {
                val op = data.readInt()
                val path = java.io.File(data.readString().orEmpty())
                val other = data.readString()
                val ok =
                    when (op) {
                        DeskProtocol.OP_DELETE -> path.deleteRecursively()
                        DeskProtocol.OP_RENAME -> other != null && path.renameTo(java.io.File(path.parentFile, other))
                        DeskProtocol.OP_MKDIR -> path.mkdirs()
                        else -> false
                    }
                if (ok && op != DeskProtocol.OP_MKDIR) run("am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE", "-d", "file://" + path.path)
                reply?.writeInt(if (ok) 1 else 0)
            }
            DeskProtocol.MEDIA_URI -> {
                val path = data.readString().orEmpty().replace("'", "''")
                val out = run("content", "query", "--uri", "content://media/external/file", "--projection", "_id", "--where", "_data='$path'")
                val id = Regex("_id=(\\d+)").find(out)?.groupValues?.get(1)
                reply?.writeString(id?.let { "content://media/external/file/$it" }.orEmpty())
            }
            DeskProtocol.GRANT -> {
                val permission = data.readString().orEmpty()
                reply?.writeString(run("pm", "grant", appPackage, permission))
            }
        }
    }

    private fun setImePolicy(id: Int) {
        runCatching {
            val wms = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null)!!
            wms.javaClass.getMethod("setDisplayImePolicy", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(wms, id, DeskProtocol.IME_POLICY_FALLBACK_DISPLAY)
            imePolicies += id
        }.onFailure { log("ime policy $id: $it") }
    }

    private fun focus(
        method: String,
        id: Int,
    ) {
        runCatching { activityTasks().let { it.javaClass.getMethod(method, Int::class.javaPrimitiveType).invoke(it, id) } }
            .onFailure { log("$method $id: ${it.cause ?: it}") }
    }

    private fun activityTasks() = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)!!

    private fun writeTasks(
        id: Int,
        reply: Parcel?,
    ) {
        val atm = activityTasks()
        val list =
            runCatching { atm.javaClass.getMethod("getAllRootTaskInfosOnDisplay", Int::class.javaPrimitiveType).invoke(atm, id) as List<*> }
                .getOrDefault(emptyList<Any>())
        var count = 0
        var top = ""
        var label = ""
        for (info in list) {
            if (info == null) continue
            val ids = runCatching { info.javaClass.getField("childTaskIds").get(info) as IntArray }.getOrNull()
            count += ids?.size ?: 1
            if (top.isEmpty()) {
                top = (runCatching { info.javaClass.getField("topActivity").get(info) }.getOrNull() as? android.content.ComponentName)?.flattenToString().orEmpty()
                val description = runCatching { info.javaClass.getField("taskDescription").get(info) }.getOrNull()
                label = (description as? android.app.ActivityManager.TaskDescription)?.label.orEmpty()
            }
        }
        reply?.writeInt(count)
        reply?.writeString(top)
        reply?.writeString(label)
    }

    private fun media(): Any? {
        mediaStrategy?.let { return it }
        val all = AudioManager::class.java.getMethod("getAudioProductStrategies").invoke(null) as List<*>
        val music = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        mediaStrategy = all.firstOrNull { it != null && it.javaClass.getMethod("supportsAudioAttributes", AudioAttributes::class.java).invoke(it, music) == true }
        return mediaStrategy
    }

    private fun setAudio(device: Int): Boolean {
        val strategyClass = Class.forName("android.media.audiopolicy.AudioProductStrategy")
        val strategy = media() ?: return false
        if (device == 0) {
            AudioManager::class.java.getMethod("removePreferredDeviceForStrategy", strategyClass).invoke(audio, strategy)
            return true
        }
        val info = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull { it.id == device } ?: return false
        val attributesClass = Class.forName("android.media.AudioDeviceAttributes")
        val attributes = attributesClass.getConstructor(AudioDeviceInfo::class.java).newInstance(info)
        AudioManager::class.java.getMethod("setPreferredDeviceForStrategy", strategyClass, attributesClass).invoke(audio, strategy, attributes)
        log("audio -> $device")
        return true
    }

    private fun writeAudio(reply: Parcel?) {
        val strategyClass = Class.forName("android.media.audiopolicy.AudioProductStrategy")
        val attributes = media()?.let { AudioManager::class.java.getMethod("getPreferredDeviceForStrategy", strategyClass).invoke(audio, it) }
        if (attributes == null) {
            reply?.writeInt(-1)
            reply?.writeString("")
            return
        }
        reply?.writeInt(attributes.javaClass.getMethod("getType").invoke(attributes) as Int)
        reply?.writeString(attributes.javaClass.getMethod("getAddress").invoke(attributes) as String)
    }

    @Synchronized
    private fun holdPower(before: String?) {
        powerBefore = before
        powerHeld = true
        run("settings", "put", "global", DeskProtocol.POWER_SETTING, "0")
        if (!powerWatched) {
            powerWatched = true
            val devices = PowerKey.devices(run("getevent", "-lp"))
            val key = PowerKey(SystemClock::uptimeMillis, ::powerPressed)
            for (path in devices) Thread { watchKeys(path, key) }.apply { isDaemon = true }.start()
            log("power key on $devices")
        }
        log("power held, was $before")
    }

    @Synchronized
    private fun releasePower() {
        if (!powerHeld) return
        powerHeld = false
        val before = powerBefore
        if (before == null) run("settings", "delete", "global", DeskProtocol.POWER_SETTING) else run("settings", "put", "global", DeskProtocol.POWER_SETTING, before)
        log("power released to $before")
    }

    private fun watchKeys(
        path: String,
        key: PowerKey,
    ) {
        runCatching {
            java.io.DataInputStream(java.io.FileInputStream(path)).use { input ->
                val event = ByteArray(PowerKey.EVENT_BYTES)
                while (true) {
                    input.readFully(event)
                    key.event(event)
                }
            }
        }.onFailure { log("keys $path: $it") }
    }

    private fun powerPressed() {
        if (!powerHeld) return
        log("power pressed")
        val target = app ?: return
        val data = Parcel.obtain()
        runCatching { target.transact(DeskProtocol.EVENT_POWER_PRESSED, data, null, IBinder.FLAG_ONEWAY) }
        data.recycle()
    }

    private fun mouseMoved(
        dx: Int,
        dy: Int,
        wheel: Int,
        sideways: Int,
        buttons: Int,
    ) {
        val target = app ?: return
        val data = Parcel.obtain()
        data.writeInt(dx)
        data.writeInt(dy)
        data.writeInt(wheel)
        data.writeInt(sideways)
        data.writeInt(buttons)
        runCatching { target.transact(DeskProtocol.EVENT_MOUSE, data, null, IBinder.FLAG_ONEWAY) }
        data.recycle()
    }

    private fun hardwareKey(
        device: Int,
        code: Int,
        value: Int,
    ) {
        val system = SYSTEM_KEYS[code]
        if (system != null) {
            val now = SystemClock.uptimeMillis()
            inject.invoke(input, KeyEvent(now, now, if (value == 0) KeyEvent.ACTION_UP else KeyEvent.ACTION_DOWN, system, if (value == 2) 1 else 0), 0)
            return
        }
        val target = app ?: return
        val data = Parcel.obtain()
        data.writeInt(device)
        data.writeInt(code)
        data.writeInt(value)
        runCatching { target.transact(DeskProtocol.EVENT_HARDWARE_KEY, data, null, IBinder.FLAG_ONEWAY) }
        data.recycle()
    }

    private fun nextLanguage() {
        val now = SystemClock.uptimeMillis()
        val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON

        fun press(
            action: Int,
            code: Int,
            meta: Int,
        ) = inject.invoke(input, KeyEvent(now, SystemClock.uptimeMillis(), action, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD), 0)
        press(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_CTRL_LEFT, ctrl)
        press(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE, ctrl)
        press(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SPACE, ctrl)
        press(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_CTRL_LEFT, 0)
    }

    private fun appLibraries() = java.io.File(run("pm", "path", appPackage).lineSequence().first().removePrefix("package:")).resolveSibling("lib/arm64")

    private fun cleanUp() {
        hardwareKeys.hold(false)
        hardwareMice.hold(false)
        releasePower()
        val all = synchronized(virtual) { virtual.values.toList().also { virtual.clear() } }
        all.forEach { it.release() }
    }

    private fun announce(self: IBinder) {
        runCatching {
            if (run("pidof", appPackage).isEmpty()) return
            val am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!
            val get = am.javaClass.methods.first { it.name == "getContentProviderExternal" }
            val token = Binder()
            val holder = get.invoke(am, authority, 0, token, "desk") ?: return
            val provider = holder.javaClass.getField("provider").get(holder)!!
            val call = provider.javaClass.methods.first { it.name == "call" && it.parameterTypes.size == 5 }
            val extras = Bundle().apply { putBinder(DeskProtocol.EXTRA_SHELL, self) }
            val source = AttributionSource.Builder(SHELL_UID).setPackageName(SHELL_PACKAGE).build()
            val reply = call.invoke(provider, source, authority, DeskProtocol.METHOD_ATTACH, null, extras) as Bundle?
            am.javaClass.methods.firstOrNull { it.name == "removeContentProviderExternalAsUser" }?.invoke(am, authority, token, 0)
            val binder = reply?.getBinder(DeskProtocol.EXTRA_APP) ?: return
            binder.linkToDeath({
                log("app gone")
                app = null
                cleanUp()
            }, 0)
            app = binder
            log("linked")
        }.onFailure { log("announce: $it") }
    }
}

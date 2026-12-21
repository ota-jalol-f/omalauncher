package dev.omalauncher.recents

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.util.Log
import androidx.annotation.WorkerThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.lang.reflect.Method
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

/** Android's task service, called through Shizuku with adb's permissions. */
class SystemTasks(
    private val context: Context,
) : TaskSource {
    override var access by mutableStateOf<TasksAccess>(TasksAccess.NotRunning)
        private set

    private var service: Any? = null
    private var snapshotManager: Any? = null

    private val received = Shizuku.OnBinderReceivedListener { refreshAccess() }
    private val dead =
        Shizuku.OnBinderDeadListener {
            service = null
            snapshotManager = null
            refreshAccess()
        }
    private val answered = Shizuku.OnRequestPermissionResultListener { _, _ -> refreshAccess() }

    init {
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addRequestPermissionResultListener(answered)
        refreshAccess()
    }

    override fun refreshAccess() {
        access =
            when {
                !installed() -> TasksAccess.NotInstalled
                !Shizuku.pingBinder() -> TasksAccess.NotRunning
                Shizuku.isPreV11() -> TasksAccess.Failed("Shizuku before v11")
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> TasksAccess.NeedsPermission
                else -> TasksAccess.Ready
            }
        Log.i(TAG, "access $access, Shizuku ${if (Shizuku.pingBinder()) "v${Shizuku.getVersion()} uid ${Shizuku.getUid()}" else "not running"}")
    }

    private fun installed() = runCatching { context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0) }.isSuccess || Shizuku.pingBinder()

    override fun requestPermission() {
        if (Shizuku.pingBinder()) Shizuku.requestPermission(PERMISSION_REQUEST)
    }

    @SuppressLint("PrivateApi")
    @WorkerThread
    private fun service(): Any {
        service?.let { return it }
        HiddenApiBypass.addHiddenApiExemptions("")
        val binder: IBinder = SystemServiceHelper.getSystemService("activity_task") ?: error("no activity_task service")
        val stub = Class.forName("android.app.IActivityTaskManager\$Stub")
        val made = stub.getMethod("asInterface", IBinder::class.java).invoke(null, ShizukuBinderWrapper(binder)) ?: error("no IActivityTaskManager")
        service = made
        return made
    }

    private fun method(
        name: String,
        vararg params: Class<*>,
    ): Method = service().javaClass.getMethod(name, *params)

    @WorkerThread
    override fun tasks(limit: Int): List<RecentTask> =
        call("getRecentTasks", emptyList()) {
            val slice = method("getRecentTasks", Int::class.java, Int::class.java, Int::class.java).invoke(service(), limit, RECENT_IGNORE_UNAVAILABLE, myUserId())
            @Suppress("UNCHECKED_CAST")
            val list = slice?.javaClass?.getMethod("getList")?.invoke(slice) as? List<ActivityManager.RecentTaskInfo> ?: emptyList()
            list.mapNotNull(::toTask).also { Log.i(TAG, "getRecentTasks: ${list.size} tasks, ${it.count { t -> !t.home }} not home") }
        }

    private fun toTask(info: ActivityManager.RecentTaskInfo): RecentTask? {
        val base = info.baseIntent
        val component = base?.component ?: info.baseActivity ?: info.topActivity ?: return null
        val label = info.taskDescription?.label?.takeIf { it.isNotBlank() }
        return RecentTask(
            id = info.taskId,
            packageName = component.packageName,
            className = component.className,
            label = label,
            userId = userIdOf(info),
            home = base?.hasCategory(Intent.CATEGORY_HOME) == true,
            baseIntent = base,
            lastActive = lastActiveOf(info),
        )
    }

    private fun lastActiveOf(info: ActivityManager.RecentTaskInfo): Long =
        runCatching { Class.forName("android.app.TaskInfo").getDeclaredField("lastActiveTime").apply { isAccessible = true }.getLong(info) }.getOrDefault(0L)

    private fun userIdOf(info: ActivityManager.RecentTaskInfo): Int =
        runCatching { info.javaClass.getField("userId").getInt(info) }.getOrDefault(myUserId())

    @WorkerThread
    override fun snapshot(taskId: Int): Bitmap? =
        call("getTaskSnapshot", null) {
            for (resolution in RESOLUTIONS) {
                val snapshot = takeSnapshot(taskId, resolution)
                val bitmap = snapshot?.let(::toBitmap)
                if (bitmap != null) return@call bitmap
                Log.i(TAG, "getTaskSnapshot($taskId, resolution $resolution): ${if (snapshot == null) "none" else "no pixels"}")
            }
            null
        }

    private fun takeSnapshot(
        taskId: Int,
        resolution: Int,
    ): Any? {
        val lowResolution = resolution == RESOLUTION_LOW
        val candidates = service().javaClass.methods.filter { it.name == "getTaskSnapshot" }.sortedBy { it.parameterCount }
        for (m in candidates) {
            val types = m.parameterTypes
            if (types.isEmpty() || types[0] != Int::class.java || types.drop(1).any { it != Boolean::class.java }) continue
            if (resolution == RESOLUTION_ANY) return null
            val flags: List<Any> = types.drop(1).mapIndexed { i, _ -> i == 0 && lowResolution }
            return m.invoke(service(), *(listOf<Any>(taskId) + flags).toTypedArray())
        }
        val manager = snapshotManager() ?: error("no getTaskSnapshot(int, boolean…) and no getTaskSnapshotManager()")
        val get = manager.javaClass.getMethod("getTaskSnapshot", Int::class.java, Long::class.java, Int::class.java)
        return get.invoke(manager, taskId, NO_CAPTURE_TIME, resolution)
    }

    /** Android 17 moved task snapshots to ITaskSnapshotManager, which IActivityTaskManager hands out. */
    @SuppressLint("PrivateApi")
    private fun snapshotManager(): Any? {
        snapshotManager?.let { return it }
        val getter = service().javaClass.methods.firstOrNull { it.name == "getTaskSnapshotManager" && it.parameterCount == 0 } ?: return null
        val direct = getter.invoke(service()) ?: return null
        val binder = direct.javaClass.getMethod("asBinder").invoke(direct) as IBinder
        val stub = Class.forName("android.window.ITaskSnapshotManager\$Stub")
        val made = stub.getMethod("asInterface", IBinder::class.java).invoke(null, ShizukuBinderWrapper(binder))
        Log.i(TAG, "using ITaskSnapshotManager")
        snapshotManager = made
        return made
    }

    private fun toBitmap(snapshot: Any): Bitmap? {
        val type = snapshot.javaClass
        val wrap = type.methods.firstOrNull { it.name == "wrapToBitmap" && it.parameterCount == 0 }
        if (wrap != null) {
            return try {
                wrap.invoke(snapshot) as? Bitmap
            } finally {
                runCatching { type.getMethod("closeBuffer").invoke(snapshot) }
            }
        }
        val colorSpace = runCatching { type.getMethod("getColorSpace").invoke(snapshot) as? ColorSpace }.getOrNull() ?: ColorSpace.get(ColorSpace.Named.SRGB)
        val hardware =
            runCatching { type.getMethod("getHardwareBuffer").invoke(snapshot) as? HardwareBuffer }.getOrNull()
                ?: runCatching { graphicBufferToHardware(type.getMethod("getSnapshot").invoke(snapshot)) }.getOrNull()
                ?: return null
        return try {
            Bitmap.wrapHardwareBuffer(hardware, colorSpace)
        } finally {
            hardware.close()
        }
    }

    private fun graphicBufferToHardware(graphicBuffer: Any?): HardwareBuffer? {
        graphicBuffer ?: return null
        val create = HardwareBuffer::class.java.getDeclaredMethod("createFromGraphicBuffer", graphicBuffer.javaClass)
        return create.invoke(null, graphicBuffer) as? HardwareBuffer
    }

    @WorkerThread
    override fun open(
        taskId: Int,
        options: Bundle?,
    ): Boolean =
        call("startActivityFromRecents", false) {
            val result = method("startActivityFromRecents", Int::class.java, Bundle::class.java).invoke(service(), taskId, options) as Int
            Log.i(TAG, "startActivityFromRecents($taskId): $result")
            result >= 0
        }

    @WorkerThread
    override fun remove(taskId: Int): Boolean =
        call("removeTask", false) {
            val removed = method("removeTask", Int::class.java).invoke(service(), taskId) as Boolean
            Log.i(TAG, "removeTask($taskId): $removed")
            removed
        }

    @WorkerThread
    override fun openAlone(taskId: Int): Boolean =
        call("openAlone", false) {
            val options = ActivityOptions.makeBasic()
            ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.java).invoke(options, WINDOWING_MODE_FULLSCREEN)
            val result = method("startActivityFromRecents", Int::class.java, Bundle::class.java).invoke(service(), taskId, options.toBundle()) as Int
            Log.i(TAG, "openAlone($taskId): $result")
            result >= 0
        }

    @WorkerThread
    override fun windowModes(): Set<WindowMode> =
        call("windowModes", emptySet()) {
            val methods = service().javaClass.methods.map { it.name }.toSet()
            buildSet {
                if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT) || "getMiuiFreeFormManagerService" in methods) add(WindowMode.Float)
                if ("startIntentInSplitScreen" in methods) add(WindowMode.Split)
            }
        }

    @WorkerThread
    override fun float(
        taskId: Int,
        bounds: Rect,
    ): Boolean =
        call("float", false) {
            val options = ActivityOptions.makeBasic().setLaunchBounds(bounds)
            ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.java).invoke(options, WINDOWING_MODE_FREEFORM)
            val result = method("startActivityFromRecents", Int::class.java, Bundle::class.java).invoke(service(), taskId, options.toBundle()) as Int
            Log.i(TAG, "float($taskId): $result")
            result >= 0
        }

    /** OEM split screen on Xiaomi ("SoSc") puts the pending intent's app beside the app that fills the screen. */
    @WorkerThread
    override fun split(
        first: RecentTask,
        second: RecentTask,
    ): Boolean =
        call("split", false) {
            val intent = second.baseIntent ?: return@call false
            val opened = method("startActivityFromRecents", Int::class.java, Bundle::class.java).invoke(service(), first.id, null) as Int
            if (opened < 0) return@call false
            Thread.sleep(SPLIT_SETTLE_MS)
            val pending =
                PendingIntent.getActivity(
                    context,
                    second.id,
                    Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            method("startIntentInSplitScreen", PendingIntent::class.java, Int::class.java, Int::class.java)
                .invoke(service(), pending, second.userId, SPLIT_POSITION_BOTTOM_OR_RIGHT)
            Log.i(TAG, "split(${first.id}, ${second.id})")
            true
        }

    private inline fun <T> call(
        name: String,
        fallback: T,
        block: () -> T,
    ): T {
        if (access != TasksAccess.Ready) return fallback
        return try {
            block()
        } catch (e: Throwable) {
            val cause = (e as? java.lang.reflect.InvocationTargetException)?.targetException ?: e
            Log.w(TAG, "$name failed on Android ${Build.VERSION.SDK_INT} (${Build.MANUFACTURER} ${Build.DISPLAY})", cause)
            if (cause is SecurityException) access = TasksAccess.Failed("$name: ${cause.message}")
            fallback
        }
    }

    private fun myUserId() = Process.myUid() / PER_USER_RANGE

    companion object {
        private const val TAG = "Recents"
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        private const val PERMISSION_REQUEST = 7311
        private const val RECENT_IGNORE_UNAVAILABLE = 0x0002
        private const val PER_USER_RANGE = 100000
        private const val NO_CAPTURE_TIME = -1L
        private const val WINDOWING_MODE_FULLSCREEN = 1
        private const val WINDOWING_MODE_FREEFORM = 5
        private const val SPLIT_POSITION_BOTTOM_OR_RIGHT = 1
        private const val SPLIT_SETTLE_MS = 350L
        private const val RESOLUTION_HIGH = 1
        private const val RESOLUTION_LOW = 2
        private const val RESOLUTION_ANY = 3
        private val RESOLUTIONS = listOf(RESOLUTION_LOW, RESOLUTION_ANY, RESOLUTION_HIGH)
    }
}

fun taskSource(context: Context): TaskSource = SystemTasks(context.applicationContext)

fun shizukuApp(context: Context): ComponentName? =
    context.packageManager.getLaunchIntentForPackage(SystemTasks.SHIZUKU_PACKAGE)?.component

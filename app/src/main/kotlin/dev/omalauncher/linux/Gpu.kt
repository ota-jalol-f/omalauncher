package dev.omalauncher.linux

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import dev.omalauncher.storage.LauncherData
import dev.omalauncher.BuildConfig
import dev.omalauncher.R
import kotlinx.coroutines.sync.Mutex
import java.io.File
import java.io.FileNotFoundException

/**
 * Each driver is a prerelease and talks to a kernel interface that Android updates can change, so it is only used
 * after a check passes, and checked again after every system update; until then apps render in software.
 */
class Gpu(
    private val context: Context,
    private val proot: Proot,
    private val pacman: Pacman,
) {
    private val prefs = LauncherData.prefs(context)

    private val spec: GpuDriver? = gpuKind(
        File("/dev/mali0").exists(),
        File("/dev/kgsl-3d0").exists(),
        runCatching { File("/sys/class/kgsl/kgsl-3d0/gpu_model").readText() }.getOrNull(),
    )?.let(GpuDrivers::of)

    val supported = spec != null

    val driverLabel: String get() = spec?.label ?: ""

    var wanted by mutableStateOf(prefs.getBoolean(WANTED, false))
        private set

    var active by mutableStateOf(false)
        private set

    var device by mutableStateOf(prefs.getString(DEVICE, null))
        private set

    var state by mutableStateOf<JobState>(JobState.Idle)
        private set

    /** What changes under the driver: the kernel and Android's own GPU driver come with system updates. */
    private val build get() = Build.FINGERPRINT + " " + System.getProperty("os.version")

    suspend fun recheck() {
        recheckDriver()
        goNative()
    }

    private suspend fun goNative() {
        if (!active || spec?.kind != GpuKind.TURNIP || !proot.burrow || state is JobState.Working) return
        val installed = runCatching { proot.hostFile(NativeMesa.STAMP).readText().trim() }.getOrNull() == NativeMesa.SHA256
        val checked = NativeMesa.SHA256 + " " + build
        val failed = "failed in ${BuildConfig.VERSION_CODE} $checked"
        val known = prefs.getString(NATIVE_CHECKED, null)
        if (installed && known == checked) {
            proot.nativeGpu = true
            return
        }
        if (known == failed) return
        if (!installed) stage(NativeMesa.ASSET, NativeMesa.BUNDLE)
        if (!installed && !run(R.string.linux_job_installing, NativeMesa.installScript())) {
            state = JobState.Idle
            return
        }
        proot.nativeGpu = true
        val works = run(R.string.linux_job_checking, NativeMesa.PROBE)
        proot.nativeGpu = works
        if (!works) state = JobState.Idle
        prefs.edit { putString(NATIVE_CHECKED, if (works) checked else failed) }
        Log.i(TAG, "programs use the GPU ${if (works) "natively" else "as before"}")
    }

    private suspend fun recheckDriver() {
        val driver = spec ?: return
        if (!wanted || active || state is JobState.Working) return
        if (!proot.hostFile(driver.driverPath).isFile) return turnOff()
        val mesaCurrent = runCatching { proot.hostFile(GpuDrivers.MESA_ZINK_STAMP).readText().trim() }
            .getOrNull() == GpuDrivers.MESA_ZINK_TAR_SHA256
        if (mesaCurrent && prefs.getString(CHECKED_BUILD, null) == build) {
            if (!proot.hostFile(driver.icdPath).isFile) {
                retireLegacyManifest(driver)
                if (!run(R.string.linux_job_installing, GpuDrivers.manifestScript(driver))) {
                    proot.graphicsEnv = SOFTWARE_ENV
                    conceal(driver)
                    return
                }
            }
            return activate(driver)
        }
        val ok = if (mesaCurrent) {
            Log.i(TAG, "system changed since the last GPU check, checking again")
            run(R.string.linux_job_checking, GpuDrivers.probeScript(driver))
        } else {
            Log.i(TAG, "the patched Mesa changed, installing it and checking again")
            stageMesaBundle()
            run(R.string.linux_job_installing, GpuDrivers.mesaZinkScript() + " && " + GpuDrivers.probeScript(driver))
        }
        if (ok) {
            activate(driver)
        } else {
            proot.graphicsEnv = SOFTWARE_ENV
            conceal(driver)
        }
    }

    suspend fun turnOn() {
        val driver = spec ?: return
        if (state is JobState.Working) return
        prefs.edit { putBoolean(WANTED, true) }
        wanted = true
        stageMesaBundle()
        retireLegacyManifest(driver)
        val script = GpuDrivers.installScript(driver) + " && " + GpuDrivers.probeScript(driver)
        if (run(R.string.linux_job_installing, script, pacman.lock)) {
            activate(driver)
            prefs.edit { remove(NATIVE_CHECKED) }
            goNative()
        } else {
            prefs.edit { putBoolean(WANTED, false) }
            wanted = false
            active = false
            proot.graphicsEnv = SOFTWARE_ENV
            conceal(driver)
        }
    }

    /** The ICD manifest goes: while it exists the Vulkan loader finds it with no env var set. */
    fun turnOff() {
        prefs.edit { putBoolean(WANTED, false).remove(CHECKED_BUILD) }
        proot.nativeGpu = false
        wanted = false
        active = false
        state = JobState.Idle
        proot.graphicsEnv = SOFTWARE_ENV
        spec?.let(::conceal)
    }

    private fun activate(driver: GpuDriver) {
        active = true
        proot.graphicsEnv = driver.env
    }

    private fun conceal(driver: GpuDriver) {
        proot.hostFile(driver.icdPath).delete()
        retireLegacyManifest(driver)
    }

    private fun retireLegacyManifest(driver: GpuDriver) = GpuDrivers.retireLegacyManifest(driver, proot.hostFile(GpuDrivers.LEGACY_MALI_ICD))

    private fun stage(
        asset: String,
        guestPath: String,
    ) {
        val dest = proot.hostFile(guestPath)
        val input = try {
            context.assets.open(asset)
        } catch (_: FileNotFoundException) {
            return
        }
        dest.parentFile?.mkdirs()
        input.use { src -> dest.outputStream().use { src.copyTo(it) } }
    }

    private fun stageMesaBundle() = stage("mesa-zink/mesa-zink.tar.xz", GpuDrivers.MESA_ZINK_BUNDLE)

    private suspend fun run(
        @StringRes action: Int,
        script: String,
        lock: Mutex? = null,
    ): Boolean {
        val (ok, tail) = proot.trackedJob(action, script, lock, root = true) { state = it }
        val name = tail.toList().firstNotNullOfOrNull { DEVICE_NAME.find(it)?.groupValues?.get(1) }
        Log.i(TAG, "${context.getString(action)}: ${if (ok) "ok, $name" else "failed: ${tail.toList().takeLast(6).joinToString(" | ")}"}")
        if (ok) {
            device = name
            prefs.edit { putString(CHECKED_BUILD, build).putString(DEVICE, name) }
        }
        return ok
    }

    companion object {
        private const val TAG = "gpu"
        private const val WANTED = "gpu_wanted"
        private const val CHECKED_BUILD = "gpu_checked_build"
        private const val DEVICE = "gpu_device"
        private const val NATIVE_CHECKED = "gpu_native_checked"

        private val DEVICE_NAME = Regex("""deviceName\s*=\s*(.+)""")
    }
}

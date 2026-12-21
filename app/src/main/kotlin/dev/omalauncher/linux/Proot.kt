package dev.omalauncher.linux

import android.content.Context
import android.util.Log
import androidx.annotation.WorkerThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import dev.omalauncher.storage.LauncherData
import dev.omalauncher.storage.PhoneStorage
import dev.omalauncher.upgrade.Managed
import dev.omalauncher.upgrade.Policy
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal fun ptraceRefused(output: String) = output.lineSequence().any { it.startsWith("proot error: ptrace(TRACEME)") }

class Proot(
    private val context: Context,
) {
    private val nativeDir = File(context.applicationInfo.nativeLibraryDir)
    val filesDir: File = context.filesDir
    val system = LinuxSystems.current(context)
    val rootfs = File(filesDir, LinuxSystems.dir(system))

    fun own(name: String) = File(filesDir, if (system == LinuxSystems.MAIN) name else "${LinuxSystems.dir(system)}-$name")
    val tmpDir = File(filesDir, "tmp")

    val runtimeDir = File(filesDir, "xdg")
    val waylandSocket = File(runtimeDir, "wayland-0")
    val keymap = File(filesDir, "keymap.xkb")

    val home = File(rootfs, "root")

    val account = LinuxAccount(rootfs)
    val locale = LinuxLocale(this)
    val applications = File(home, ".local/share/applications")
    val launcherConfig = File(home, ".config/omalauncher")

    /**
     * A listable stand-in for /sys: apps may only read /sys/devices/system/cpu,
     * and tools like btop abort when they can't walk the directories above it.
     */
    val sysDir = File(filesDir, "sys")

    val udevDir = File(filesDir, "udev")

    /** Stand-ins for /proc files Android hides from apps. */
    val procShim = ProcShim(File(filesDir, "proc"))

    @Volatile var graphicsEnv: List<String> = SOFTWARE_ENV

    private val prefs = LauncherData.prefs(context)

    var cpuPinning by mutableStateOf(prefs.getBoolean(CPU_PINNING, true))
        private set

    fun changeCpuPinning(on: Boolean) {
        cpuPinning = on
        prefs.edit { putBoolean(CPU_PINNING, on) }
    }

    private val burrowBinary = File(nativeDir, "libburrow.so")

    val burrowOffered = burrowBinary.isFile

    var burrow by mutableStateOf(burrowOffered && prefs.getBoolean(BURROW, true))
        private set

    var engineFailed by mutableStateOf(false)
        private set

    private val burrowStore = File(rootfs, ".l2s")

    @WorkerThread
    fun switchEngine(toBurrow: Boolean): Boolean {
        val before = burrow
        burrow = toBurrow && burrowOffered
        val works = burrow == toBurrow && runCatching { if (toBurrow) readyForBurrow(); probe() }.onFailure { Log.w(TAG, "the engine switch failed", it) }.getOrDefault(false)
        if (works) prefs.edit { putBoolean(BURROW, burrow) } else burrow = before
        engineFailed = !works
        Log.i(TAG, "engine: ${if (burrow) "burrow" else "proot"}${if (works) "" else ", the other one didn't work"}")
        return works
    }

    fun forgetEngine() {
        burrow = burrowOffered
        engineFailed = false
        prefs.edit { remove(BURROW) }
    }

    private fun readyForBurrow() {
        makeBurrowStore()
        linkStore.mkdirs()
        val started = System.currentTimeMillis()
        val result = LinkChains.of(rootfs, linkStore, burrowStore).gather()
        Log.i(TAG, "hard links: $result, ${System.currentTimeMillis() - started} ms")
    }

    private fun makeBurrowStore() {
        if (!rootfs.isDirectory || burrowStore.isDirectory) return
        val closed = !rootfs.canWrite()
        if (closed) rootfs.setWritable(true, true)
        try {
            check(burrowStore.mkdir() || burrowStore.isDirectory) { "couldn't make $burrowStore" }
        } finally {
            if (closed) rootfs.setWritable(false, true)
        }
    }

    private val nameCheck = File(nativeDir, "libexecfn.so")

    private fun probe(): Boolean {
        if (nameCheck.isFile && rootfs.isDirectory) {
            val target = File(rootfs, NAME_CHECK.removePrefix("/"))
            if (target.length() != nameCheck.length()) {
                target.parentFile?.mkdirs()
                nameCheck.copyTo(target, overwrite = true)
                target.setExecutable(true, false)
            }
        }
        val process = process(PROBE, root = true).start()
        process.outputStream.close()
        val out = StringBuffer()
        val reader = thread(isDaemon = true) { runCatching { process.inputStream.bufferedReader().forEachLine { out.appendLine(it) } } }
        val ended = process.waitFor(PROBE_SECONDS, TimeUnit.SECONDS)
        if (!ended) killTree(process) else reader.join(1_000)
        val works = ended && process.exitValue() == 0 && PROBE_WORD in out
        if (!works) Log.w(TAG, "the engine's check failed: ${out.toString().takeLast(400)}")
        return works
    }

    @Volatile var stopped = false

    private val fastLaneSource = File(nativeDir, "libfastpath.so")
    private val fastLane = File(rootfs, FAST_LANE.removePrefix("/"))

    val inputDir = File(filesDir, "input")
    private val gamepadsSource = File(nativeDir, "libgamepads.so")
    private val gamepads = File(rootfs, GAMEPADS.removePrefix("/"))

    /**
     * Where proot keeps the files behind hard links, which Android denies apps: each link is a symlink into here
     * (--link2symlink, PROOT_L2S_DIR). Without it they sit next to the link, and a program that links a directory
     * entry by entry (uv out of its cache) trips over them; links made before stay where they are and keep working
     * (patches/proot/0004). Inside the rootfs, so they are on its filesystem and go when it does.
     */
    private val linkStore = File(rootfs, "var/lib/proot/l2s")

    private val homeBinds =
        listOf(
            ".local/share/omarchy" to LauncherData.omarchyDir(context),
            ".config/omalauncher/widgets" to LauncherData.widgetsDir(context),
            ".config/omalauncher/style" to LauncherData.styleDir(context),
            ".config/omalauncher/home" to LauncherData.homeDir(context),
            ".config/omarchy/themes" to LauncherData.userThemesDir(context),
            ".config/omarchy/backgrounds" to LauncherData.userBackgroundsDir(context),
        )

    private val dataBinds get() = homeBinds.map { (path, host) -> "${account.home}/$path" to host }

    /**
     * Android's Chinese, Japanese and Korean font, which the guest has none of (Arch's is ~300 MB).
     * Absent on some devices; the guest then goes without, as before.
     */
    private val cjkFont = File("/system/fonts/NotoSansCJK-Regular.ttc")

    @Volatile var nativeGpu = false

    val showsGpu get() = burrow && nativeGpu && renderNode.usable

    private val renderNode = RenderNode(File(filesDir, "gpu-node"), File(rootfs, NativeMesa.LIBRARY.removePrefix("/")))

    private val fixedBinds get() = listOf("/tmp" to tmpDir, "/dev/shm" to tmpDir, "/dev/input" to inputDir, GUEST_RUNTIME_DIR to runtimeDir, ROOT_RUNTIME_DIR to runtimeDir, "/run/udev" to udevDir) + dataBinds

    private val storageBinds = if (PhoneStorage.supported()) listOf(PhoneStorage.GUEST to PhoneStorage.root) else emptyList()

    private val binds get() = fixedBinds + storageBinds

    /** Android's CJK font is the one file bound: the rootfs has only its empty stand-in, which the built-in terminal failed to read as a font. */
    fun hostFile(guestPath: String): File {
        if (guestPath == GUEST_CJK_FONT && cjkFont.isFile) return cjkFont
        for ((guest, host) in binds) {
            if (guestPath == guest || guestPath.startsWith("$guest/")) return File(host, guestPath.removePrefix(guest).removePrefix("/"))
        }
        return File(rootfs, guestPath.removePrefix("/"))
    }

    private val visible by lazy { (listOf(rootfs) + binds.map { it.second }).map { it.canonicalFile } }

    fun guestVisible(real: File) = visible.any { real.startsWith(it) }

    private val storageMount get() = File(rootfs, PhoneStorage.GUEST.removePrefix("/"))

    val guestFs by lazy { GuestFs(::hostFile, ::guestVisible) }

    /**
     * Where a guest path that Linux or a widget names is on the Android side, as the guest sees it:
     * `..` stops at /, links are followed inside the guest. Null for a link in a loop or out of the
     * guest, so no path reaches the launcher's own files ([hostFile] is for paths of our own).
     */
    fun guestFile(guestPath: String): File? = runCatching { guestFs.host(guestPath) }.getOrNull()

    fun guestPath(host: File): String? {
        for ((guest, dir) in binds) {
            if (host.startsWith(dir)) return (guest + "/" + host.relativeTo(dir).path).trimEnd('/')
        }
        return if (host.startsWith(rootfs)) "/" + host.relativeTo(rootfs).path else null
    }

    fun showDevices(names: List<String>) {
        if (rootfs.isDirectory && names.isNotEmpty()) DeviceList(File(rootfs, "dev")).write(*names.toTypedArray())
    }

    /** Call once, before any guest runs. */
    fun prepare() {
        discardTmp()
        LauncherData.deleteTree(runtimeDir)
        runtimeDir.mkdirs()
        // proot skips a bind whose host directory is missing, and the guest would then write into the rootfs.
        // The empty mount points make the bound directories show up in listings of their parents.
        inputDir.mkdirs()
        File(udevDir, "data").mkdirs()
        if (rootfs.isDirectory) File(rootfs, "run/udev").mkdirs()
        for ((guest, host) in dataBinds) {
            host.mkdirs()
            if (rootfs.isDirectory) File(rootfs, guest.removePrefix("/")).mkdirs()
        }
        // Its mount point, so / lists it; Android 10 has none (an empty one is all that's left there).
        if (rootfs.isDirectory) storageMount.let { if (PhoneStorage.supported()) it.mkdirs() else it.delete() }
        releasePacman()
        // An empty stand-in, so fontconfig lists the bound font when it reads the directory.
        if (rootfs.isDirectory) {
            val stub = File(rootfs, GUEST_CJK_FONT.removePrefix("/"))
            if (cjkFont.isFile) {
                stub.parentFile?.mkdirs()
                stub.createNewFile()
            } else {
                stub.delete()
            }
        }
        if (rootfs.isDirectory) DeviceList(File(rootfs, "dev")).write(VideoDecoder.DEVICE)
        File(rootfs, GUEST_RUNTIME_DIR.removePrefix("/")).run { if (rootfs.isDirectory) mkdirs() }
        for (sub in listOf("devices/system/cpu", "class", "block", "bus", "dev", "fs", "kernel")) File(sysDir, sub).mkdirs()
        // The stand-in was bound over /usr/bin/bwrap, which left proot's empty mount point there; no package owned
        // it, so pacman refused to install bubblewrap and everything needing it (glycin, so GTK apps). A real
        // bwrap is never empty.
        File(rootfs, "usr/bin/bwrap").takeIf { it.isFile && it.length() == 0L }?.delete()
        File(filesDir, "bwrap-shim").delete()
        if (burrow && rootfs.isDirectory) {
            val works = runCatching { makeBurrowStore(); stopped || probe() }.onFailure { Log.w(TAG, "burrow didn't start", it) }.getOrDefault(false)
            if (!works) {
                burrow = false
                engineFailed = true
                prefs.edit { putBoolean(BURROW, false) }
            }
        }
    }

    private fun releasePacman() {
        File(rootfs, "var/lib/pacman/db.lck").delete()
        Pacman.dropUnfinished(File(rootfs, "var/lib/pacman/local")).takeIf { it.isNotEmpty() }?.let { Log.w("proot", "unfinished pacman entries dropped: $it") }
    }

    fun stop() {
        stopped = true
        killAll()
        releasePacman()
    }

    private val discardedTmp = File(filesDir, "tmp-discarded")

    private fun discardTmp() {
        discardedTmp.mkdirs()
        if (tmpDir.exists() && !tmpDir.renameTo(File(discardedTmp, System.nanoTime().toString()))) LauncherData.deleteTree(tmpDir)
        tmpDir.mkdirs()
        thread(name = "tmp-discard", isDaemon = true) {
            runCatching { LauncherData.deleteTree(discardedTmp) }.onFailure { Log.w("proot", "old /tmp", it) }
        }
    }

    /**
     * The bwrap stand-in (assets/bwrap-shim.sh): user namespaces are unavailable under proot, so the real one
     * fails. glycin and Codex look for bwrap on PATH, where /usr/local/bin precedes the package's /usr/bin.
     */
    fun managed(): List<Managed> =
        listOf(
            Managed.asset(context, "bwrap-shim.sh", File(rootfs, "usr/local/bin/bwrap"), Policy.Owned, executable = true),
            Managed.asset(context, VideoDecoder.ASSET, videoDriver, Policy.Owned),
        ) +
            (if (fastLaneSource.isFile) listOf(Managed(fastLane, Policy.Owned) { fastLaneSource.readBytes() }) else emptyList()) +
            if (gamepadsSource.isFile) listOf(Managed(gamepads, Policy.Owned) { gamepadsSource.readBytes() }) else emptyList()

    private val videoDriver = File(rootfs, VideoDecoder.DRIVER.removePrefix("/"))

    private fun videoEnv() = if (VideoDecoder.listening && videoDriver.isFile) VideoDecoder.env else emptyList()

    private fun sessionEnv(): List<String> =
        listOf(if (SessionBus.hasSecrets(rootfs)) "XDG_CURRENT_DESKTOP=Omalauncher:GNOME" else "XDG_CURRENT_DESKTOP=Omalauncher") +
            (if (SessionBus.hasSsh(rootfs)) listOf("SSH_AUTH_SOCK=${SessionBus.SSH_AGENT}") else emptyList()) +
            if (SessionBus.hasX11(rootfs)) listOf("DISPLAY=${SessionBus.X11_DISPLAY}") else emptyList()

    val hasSoundCard get() = burrow && SoundCard.listening

    val user get() = account.name.takeIf { burrow }

    private fun command(
        script: String,
        keepChildren: Boolean,
        root: Boolean,
        localized: Boolean,
    ): List<String> {
        if (burrow) makeBurrowStore()
        val user = user.takeIf { !root }

        fun at(file: File) = if (burrow) file.canonicalPath else file.path
        val engine =
            if (burrow) {
                listOf(burrowBinary.path, "-r", at(rootfs)) + (if (user != null) listOf("-u", account.ids.orEmpty()) else emptyList()) + (if (keepChildren) listOf("--keep-children") else emptyList()) +
                    (if (system == LinuxSystems.OMARCHY) listOf("--cgroup") else emptyList())
            } else {
                listOf(File(nativeDir, "libproot.so").path) + (if (keepChildren) emptyList() else listOf("--kill-on-exit")) + listOf("--link2symlink", "-0", "-r", rootfs.path)
            }
        return engine +
            procShim.binds.flatMap { (guest, host) -> listOf("-b", "${at(host)}:$guest") } +
            listOf(
                "-b", "/dev",
                "-b", "/proc",
                "-b", "${at(sysDir)}:/sys",
                "-b", "/sys/devices/system/cpu",
            ) + (if (showsGpu) renderNode.binds(::at) + VideoDecoder.bindings(runtimeDir).flatMap { (guest, host) -> listOf("-b", "${at(host)}:$guest") } else emptyList()) + (if (burrow) (SoundCard.bindings(runtimeDir) + LinuxCamera.bindings(runtimeDir)).flatMap { (guest, host) -> listOf("-b", "${at(host)}:$guest") } else emptyList()) + (if (cjkFont.isFile) listOf("-b", "${cjkFont.path}:$GUEST_CJK_FONT") else emptyList()) +
            binds.flatMap { (guest, host) -> listOf(if (burrow && host != PhoneStorage.root) "-B" else "-b", "${at(host)}:$guest") } +
            listOf("-w", account.home) +
            (if (burrow) listOf("--") else emptyList()) +
            listOf(
                "/usr/bin/env", "-i",
                "HOME=${account.home}",
                "USER=${user ?: "root"}",
                "LOGNAME=${user ?: "root"}",
                "LANG=${if (localized && !root) locale.current else LinuxLocale.PLAIN}",
                "TZ=${java.util.TimeZone.getDefault().id}",
                "TERM=xterm-256color",
                "PATH=/usr/local/sbin:/usr/local/bin:/usr/bin:/usr/sbin:${account.home}/.local/bin:${account.home}/.local/share/mise/shims",
                // mise's default npm installer hardlinks packages out of its store in ~/.cache/mise; under proot
                // (--link2symlink) those become symlinks into the store, and `mise cache clear` after installs and
                // updates then breaks them (Grok: "no platform binary installed"). npm copies the files.
                "MISE_NPM_PACKAGE_MANAGER=npm",
                "DISABLE_AUTOUPDATER=1",
                "OPENCODE_DISABLE_AUTOUPDATE=1",
                "GROK_DISABLE_AUTOUPDATER=1",
                "EDITOR=$EDIT_COMMAND",
                "VISUAL=$EDIT_COMMAND",
                "XDG_RUNTIME_DIR=$GUEST_RUNTIME_DIR",
                "DBUS_SESSION_BUS_ADDRESS=${SessionBus.ADDRESS}",
                "WAYLAND_DISPLAY=${waylandSocket.name}",
                "OMA_HARDWARE_BUFFERS=${waylandSocket.name}",
                "XDG_SESSION_TYPE=wayland",
                "GDK_BACKEND=wayland,x11",
                "QT_QPA_PLATFORM=wayland;xcb",
                "MOZ_ENABLE_WAYLAND=1",
                "MOZ_SHM_NO_SEALS=1",
                "SDL_VIDEODRIVER=wayland,x11",
                "SDL_JOYSTICK_DISABLE_UDEV=1",
                "GILRS_DISABLE_UDEV=1",
                "SYSTEMD_DEVICE_VERIFY_SYSFS=0",
            ) + sessionEnv() + (if (showsGpu) NativeMesa.env + videoEnv() else graphicsEnv) +
            // Only once the library is there: the dynamic linker complains on every start about one it can't find.
            listOfNotNull(GAMEPADS.takeIf { gamepads.isFile }, FAST_LANE.takeIf { !burrow && cpuPinning && fastLane.isFile })
                .takeIf { it.isNotEmpty() }
                ?.let { listOf("LD_PRELOAD=${it.joinToString(":")}") }
                .orEmpty() +
            listOf("/bin/sh", "-c", script)
    }

    /**
     * Kills every proot we started and every guest process: before the rootfs
     * is deleted. A SIGKILLed proot doesn't take its tracees along
     * (--kill-on-exit needs a clean exit); they run on untraced and spin, so
     * they go too, found by their executable, proot's loader. Our own
     * processes are the only ones whose /proc entries we can read.
     */
    fun killAll() {
        val proot = File(nativeDir, "libproot.so").path
        val loader = File(nativeDir, "libproot-loader.so").path
        for (dir in File("/proc").listFiles().orEmpty()) {
            val pid = dir.name.toIntOrNull() ?: continue
            val argv0 = runCatching { File(dir, "cmdline").readBytes().takeWhile { it != 0.toByte() }.toByteArray().decodeToString() }.getOrNull()
            val exe = runCatching { android.system.Os.readlink(File(dir, "exe").path) }.getOrNull()
            if (argv0 == proot || exe == loader || exe == burrowBinary.path) runCatching { android.system.Os.kill(pid, android.system.OsConstants.SIGKILL) }
        }
    }

    /**
     * A guest `sh -c [script]`, stderr merged into stdout. Needs [prepare] to have run; fails while Linux is [stopped].
     *
     * What the script leaves running is killed when it exits (--kill-on-exit), so a widget's or an agent's command
     * can't pile up background processes. [keepChildren] is for launching an app: one whose launcher starts the real
     * program and exits (VS Code's `code`) lost its window a moment after it opened. proot then stays until the last
     * of them is gone, and exits with that one's status instead of the script's. [killAll] ends them like any other.
     */
    fun process(
        script: String,
        keepChildren: Boolean = false,
        root: Boolean = false,
        localized: Boolean = false,
    ): ProcessBuilder {
        if (stopped) throw java.io.IOException("Linux is stopped")
        return ProcessBuilder(command(script, keepChildren, root, localized)).apply {
            environment().apply {
                clear()
                put("PROOT_LOADER", File(nativeDir, "libproot-loader.so").path)
                put("PROOT_TMP_DIR", tmpDir.path)
                put("LD_LIBRARY_PATH", nativeDir.path)
                // The real path: proot compares it with the ones it resolved, and /data/user/0 is a symlink.
                if (rootfs.isDirectory && (linkStore.isDirectory || linkStore.mkdirs())) put("PROOT_L2S_DIR", linkStore.canonicalPath)
                if (!cpuPinning) {
                    put("PROOT_HOME_CPU", "off")
                    put("PROOT_FASTPATH", "off")
                }
            }
            redirectErrorStream(true)
        }
    }

    fun ptyCommand(script: String): Pair<List<String>, List<String>> {
        val builder = process(script, localized = true)
        return builder.command() to builder.environment().map { (name, value) -> "$name=$value" }
    }

    companion object {
        private const val TAG = "proot"

        private const val CPU_PINNING = "proot_cpu_pinning"

        private const val BURROW = "linux_engine_burrow"

        private const val PROBE_SECONDS = 20L

        private const val PROBE_WORD = "engine-works"

        private const val NAME_CHECK = "/usr/local/libexec/omalauncher/execfn"

        private const val PROBE =
            "set -e; [ \"$(id -u)\" = 0 ]; pacman -Q pacman >/dev/null; d=$(mktemp -d); echo a > \$d/a; ln \$d/a \$d/b; " +
                "[ \"$(stat -c %h \$d/b)\" = 2 ]; rm \$d/a; [ \"$(cat \$d/b)\" = a ]; rm -r \$d; " +
                "cd /tmp; mkdir .engine; cd .engine; echo c > c; [ \"$(pwd)\" = /tmp/.engine ]; cd ..; rm -r .engine; " +
                "f=/root/.cache/omalauncher-engine; mkdir -p /root/.cache; rm -f \$f.1 \$f.2; echo b > \$f.1; ln \$f.1 \$f.2; rm \$f.1; [ \"$(cat \$f.2)\" = b ]; rm \$f.2; " +
                "[ ! -x $NAME_CHECK ] || { ln -sf $NAME_CHECK /tmp/.engine-name; [ \"$(/tmp/.engine-name)\" = /tmp/.engine-name ]; rm /tmp/.engine-name; }; echo $PROBE_WORD | cat"

        const val GUEST_HOME = "/root"

        const val GUEST_DOWNLOADS = "$GUEST_HOME/Downloads"

        const val GUEST_RUNTIME_DIR = "/run/user/${LinuxAccount.ID}"

        private const val ROOT_RUNTIME_DIR = "/run/user/0"

        private const val FAST_LANE = "/usr/local/lib/libfastpath.so"
        private const val GAMEPADS = "/usr/local/lib/libgamepads.so"

        private const val GUEST_CJK_FONT = "/usr/share/fonts/android/NotoSansCJK-Regular.ttc"
    }
}

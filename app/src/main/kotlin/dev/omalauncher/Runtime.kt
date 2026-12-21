package dev.omalauncher

import androidx.annotation.MainThread
import android.app.ActivityManager
import dev.omalauncher.recents.taskSource
import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.content.Intent
import android.net.Uri
import android.util.DisplayMetrics
import android.util.Log
import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.edit
import androidx.core.net.toUri
import android.widget.Toast
import dev.omalauncher.linux.LinuxSystems
import dev.omalauncher.linux.AGENTS
import dev.omalauncher.linux.Appearance
import dev.omalauncher.linux.Agent
import dev.omalauncher.linux.AgentStore
import dev.omalauncher.linux.AppRemoval
import dev.omalauncher.linux.AudioBridge
import dev.omalauncher.linux.BatteryFiles
import dev.omalauncher.linux.MicBridge
import dev.omalauncher.linux.Bootstrap
import dev.omalauncher.linux.ChildProcesses
import dev.omalauncher.linux.LinuxServices
import dev.omalauncher.linux.SoundCard
import dev.omalauncher.linux.VideoDecoder
import dev.omalauncher.linux.EDIT_COMMAND
import dev.omalauncher.linux.FILES_COMMAND
import dev.omalauncher.linux.OMATERMINAL_COMMAND
import dev.omalauncher.linux.TERMINAL_COMMAND
import dev.omalauncher.linux.ASSISTANT_COMMAND
import dev.omalauncher.linux.VOICE_COMMAND
import dev.omalauncher.linux.Gamepads
import dev.omalauncher.linux.Gpu
import dev.omalauncher.linux.LinuxApp
import dev.omalauncher.linux.LinuxAppList
import dev.omalauncher.linux.LinuxDns
import dev.omalauncher.linux.LinuxState
import dev.omalauncher.linux.MissingApp
import dev.omalauncher.linux.MissingApps
import dev.omalauncher.linux.OpenBridge
import dev.omalauncher.linux.PhoneBridge
import dev.omalauncher.linux.ScreenCommands
import dev.omalauncher.system.ScreenApps
import dev.omalauncher.linux.ComputerLink
import dev.omalauncher.linux.DeviceSync
import dev.omalauncher.linux.Pacman
import dev.omalauncher.linux.Proot
import dev.omalauncher.linux.SessionBus
import dev.omalauncher.linux.SystemUpdates
import dev.omalauncher.linux.LauncherFont
import dev.omalauncher.linux.guestSymbolFont
import dev.omalauncher.linux.TerminalFont
import dev.omalauncher.linux.UdevRecords
import dev.omalauncher.linux.bundledIcons
import dev.omalauncher.linux.defaultApps
import dev.omalauncher.linux.LinuxAccount
import dev.omalauncher.linux.LinuxCamera
import dev.omalauncher.linux.appFlags
import dev.omalauncher.linux.matches
import dev.omalauncher.linux.run
import dev.omalauncher.linux.shellQuote
import dev.omalauncher.linux.ReturningLink
import dev.omalauncher.linux.ownSchemes
import dev.omalauncher.linux.returningLink
import dev.omalauncher.system.openUrl
import dev.omalauncher.theme.Style
import dev.omalauncher.theme.StyleStore
import dev.omalauncher.theme.ThemeStore
import dev.omalauncher.theme.WallpaperFile
import dev.omalauncher.theme.windowScale
import dev.omalauncher.theme.wallpaperProblems
import dev.omalauncher.ui.home.Gestures
import dev.omalauncher.ui.KeyboardBridge
import dev.omalauncher.assistant.Assistant
import dev.omalauncher.assistant.PhoneModel
import dev.omalauncher.hearing.Diarize
import dev.omalauncher.hearing.Voices
import dev.omalauncher.hearing.LanguageId
import dev.omalauncher.voice.SupertonicModel
import dev.omalauncher.voice.ParakeetModel
import dev.omalauncher.hearing.LocalModel
import dev.omalauncher.net.ResumeDownloads
import dev.omalauncher.voice.Speaker
import dev.omalauncher.voice.VoiceSession
import dev.omalauncher.ui.home.TerminalTiles
import dev.omalauncher.ui.terminal.FontFilesCache
import dev.omalauncher.ui.terminal.TerminalWindows
import dev.omalauncher.terminal.TerminalLibrary
import dev.omalauncher.ui.WindowManager
import dev.omalauncher.ui.STORE_BAG_SVG
import dev.omalauncher.graphics.bitmapMask
import dev.omalauncher.theme.Palette
import dev.omalauncher.graphics.decodeImageIcon
import dev.omalauncher.graphics.decodeSvgIcon
import dev.omalauncher.ui.storeSvg
import dev.omalauncher.upgrade.Provisioner
import dev.omalauncher.wayland.AndroidClipboard
import dev.omalauncher.wayland.GuestImages
import dev.omalauncher.wayland.OutputInfo
import dev.omalauncher.wayland.WaylandServer
import dev.omalauncher.wayland.XdgToplevel
import dev.omalauncher.widgets.render.ShaderGuard
import dev.omalauncher.widgets.Shortcut
import dev.omalauncher.widgets.WidgetEngine
import dev.omalauncher.widgets.WidgetSpec
import dev.omalauncher.widgets.app
import dev.omalauncher.widgets.lang.Program
import dev.omalauncher.widgets.runtime.Dictation
import dev.omalauncher.widgets.runtime.WidgetSpeaker
import dev.omalauncher.widgets.runtime.WidgetTranslator
import dev.omalauncher.widgets.runtime.PhoneLocation
import dev.omalauncher.widgets.runtime.StepCounter
import dev.omalauncher.widgets.runtime.PhoneCalendar
import dev.omalauncher.widgets.runtime.NotificationDots
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import dev.omalauncher.audio.AudioBus
import dev.omalauncher.apps.AndroidAppCatalog
import dev.omalauncher.apps.AppUsage
import dev.omalauncher.apps.androidAppKey
import dev.omalauncher.apps.androidShortcutKey
import dev.omalauncher.graphics.PixelIcons
import dev.omalauncher.graphics.pixelTile
import dev.omalauncher.linux.LinuxAppCatalog
import dev.omalauncher.backup.Backup
import dev.omalauncher.storage.LauncherData
import dev.omalauncher.storage.PhoneFolders
import dev.omalauncher.theme.LauncherStyle

class Runtime(
    private val context: Context,
) {
    val proot = Proot(context)

    var photos: dev.omalauncher.ui.PhotoTaker? = null

    val photoRequest = dev.omalauncher.ui.PhotoRequest()
    val wm = WindowManager()
    val server = WaylandServer(proot.waylandSocket.path, wm) { proot.showsGpu }.also { wm.server = it }
    private val guestImages = GuestImages(context, File(proot.tmpDir, "clipboard"), proot::guestPath)
    val keyboard = KeyboardBridge(wm, guestImages)
    val terminals = TerminalTiles(this)
    val style = StyleStore(context)
    val terminalFont = TerminalFont(proot, style)
    val launcherFont = LauncherFont(proot, style, context.resources).also { it.restore() }
    val gestures = Gestures(context, style)
    val linuxApps = LinuxAppCatalog(context, proot)
    val androidApps = AndroidAppCatalog(context)
    val usage = AppUsage(context)
    val tasks by lazy { taskSource(context) }
    val themes = ThemeStore(context, proot, style, isLinux = { linux }, onConfigChanged = ::syncGuest)
    private val audio = AudioBridge(proot)

    val mic = AudioBus(context)

    private val micBridge = MicBridge(proot, mic)
    private val batteryFiles = BatteryFiles(context, proot.sysDir)
    private val sessionBus = SessionBus(proot)
    val screenShare = dev.omalauncher.linux.ScreenShare(proot)
    val services =
        LinuxServices(
            context,
            proot,
            nameOf = { entry, app -> linuxApps.apps.firstOrNull { it.matches(entry ?: app) }?.name ?: app.ifEmpty { entry.orEmpty() } },
            openApp = { entry, app -> focusLinux(entry ?: app) },
            screenShare = screenShare,
        )
    private val appearance = Appearance(proot)
    private val openBridge =
        OpenBridge(
            proot,
            onOpenLink = ::openLink,
            onOpenFiles = ::openFiles,
            onOpenFile = ::openFile,
            onOpenVoice = ::openVoice,
            onOpenTerminal = { scope.launch { openOmaterminal() } },
            onEdit = ::edit,
        )
    val gamepads = Gamepads(context, proot.inputDir, UdevRecords(proot.sysDir, File(proot.udevDir, "data")))
    val agents = AgentStore(proot, text = { id, arg -> context.getString(id, arg) }, onChanged = ::syncGuest)
    val pacman = Pacman(context, proot)
    val widgets = WidgetEngine(context, proot, this)
    val missingApps = MissingApps(LinuxAppList(context.filesDir), pacman) { widgets.missing.values.flatten() }

    internal val shaderGuard by lazy { ShaderGuard.of(context) }

    val widgetSpeaker = WidgetSpeaker(context, mic)

    val dictation = Dictation(context, mic, widgetSpeaker::spokeSince).also { d -> widgetSpeaker.onSpokenOver = d::cut }

    val widgetTranslator = WidgetTranslator(context)

    val location = PhoneLocation(context)

    val calendar = PhoneCalendar(context)

    val steps = StepCounter(context)

    val phoneFolders = PhoneFolders(context)

    val backup by lazy { Backup(context, proot, pacman) }

    /** `omalauncher` in the guest; `phone` is its old name. */
    val screenApps by lazy { ScreenApps(context) }

    private val screenCommands by lazy {
        ScreenCommands(ScreenAgent.declared(context), { ScreenAgent.control }, screenApps, save = { path, png ->
            proot.guestFile(path)?.takeIf { it.parentFile?.isDirectory == true }?.let { file ->
                runCatching { file.writeBytes(png) }.getOrNull()?.let { proot.guestFs.normalize(path) }
            }
        })
    }

    private val phoneBridge by lazy { PhoneBridge(context, proot, location, { widgets.visible }, calendar, steps, { widgets.airpods }, { widgets.surroundings }, phoneFolders, { computerLink }, { deviceSync }, { screenCommands }, { desk.agent.run(it) }, scope) }

    /** Computers linked through the Omarchy plugin, over SSH to the guest. */
    val computerLink: ComputerLink by lazy { ComputerLink(context, proot, widgets, themes, scope, { deviceSync.devices.isNotEmpty() }).also { it.onPauseChanged = { deviceSync.pauseChanged() } } }

    val deviceSync: DeviceSync by lazy { DeviceSync(context, proot, { computerLink.phoneId }, { computerLink.paused }, scope) }

    val speaker = Speaker(context)

    private val voiceSession = lazy { VoiceSession(context, proot, agents, speaker) }
    val voice by voiceSession
    val assistant by lazy { Assistant(context, proot, agents, speaker, mic) { Triple(voice.language, voice.voice, voice.rate) } }

    private val resumeDownloads =
        ResumeDownloads(context) {
            LocalModel.ALL.map { it.files } + listOf(ParakeetModel.files, SupertonicModel.files, LanguageId.files, Voices.files, Diarize.files, PhoneModel.files)
        }.also { it.start() }

    init {
        agents.release = { agent -> voiceSession.isInitialized() && voice.release(agent.bin) }
    }
    val updates = SystemUpdates(proot, pacman, agents)

    val launcherUpdates = LauncherUpdates(context)

    val announcements = dev.omalauncher.net.Announcements(context)
    val gitHubStars = dev.omalauncher.net.GitHubStars(context)
    val hallOfFame = dev.omalauncher.ui.settings.HallOfFamePosts(context)
    val gpu = Gpu(context, proot, pacman)

    private val dns = LinuxDns(context, proot.rootfs)

    private val launcherFiles = Provisioner(proot.filesDir, LauncherData.LAUNCHER_MANIFEST, listOf(widgets::managed, style::managed))

    val provisioner: Provisioner =
        Provisioner(
            proot.filesDir,
            proot.own(LauncherData.GUEST_MANIFEST).name,
            listOf(
                { defaultApps(proot.applications, omaterminal = TerminalLibrary.available) },
                { appFlags(proot.home, asRoot = proot.user == null) },
                { bundledIcons(context, proot.home) },
                { guestSymbolFont(context, proot.rootfs) },
                openBridge::managed,
                { phoneBridge.managed() },
                { computerLink.managed() },
                { deviceSync.managed() },
                proot::managed,
                pacman::managed,
                agents::managed,
                sessionBus::managed,
                themes::managed,
                widgets::guestManaged,
            ),
        )
    val bootstrap = Bootstrap(context, proot, agents, pacman, provisioner)

    private val scope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, e -> Log.e(TAG, "background job failed", e) })

    val terminalWindows = TerminalWindows(proot, scope, FontFilesCache { File(context.cacheDir, "terminal-fonts") })
    private var started = false
    private var prepared = false

    private val prefs = LauncherData.prefs(context)

    /** Installs from before Linux was optional count as done. */
    var launcherReady by mutableStateOf(prefs.getBoolean(SETUP_DONE, false) || bootstrap.wanted)
        private set

    private var linux by mutableStateOf(false)

    val linuxReady get() = linux

    val desk by lazy { dev.omalauncher.ui.desk.DeskHost(context, this) }

    val linuxRunning get() = linux

    private var linuxJob: Job? = null

    var linuxStopped by mutableStateOf(prefs.getBoolean(LINUX_STOPPED, false))
        private set

    private fun saveStopped(stopped: Boolean) {
        linuxStopped = stopped
        prefs.edit { putBoolean(LINUX_STOPPED, stopped) }
    }

    private suspend fun reportWallpaperProblems() {
        var known = emptyList<String>()
        snapshotFlow { Triple(style.style, themes.current, widgets.specs.toList()) to style.errors }
            .collectLatest { (inputs, errors) ->
                val (style, theme, specs) = inputs
                if (theme == null || specs.isEmpty()) return@collectLatest
                val files = specs.associate { it.file.name to WallpaperFile(it.kind, it.program != null) }
                val problems = withContext(Dispatchers.IO) { wallpaperProblems(style, theme.name, files) { theme.backgroundNamed(it) != null } }
                val solved = known - problems.toSet()
                known = problems
                if (solved.isNotEmpty()) this.style.solved(solved)
                (problems - errors.toSet()).forEach(this.style::report)
            }
    }

    init {
        proot.stopped = linuxStopped
        // Saved, so removing Linux later doesn't bring the first-run screen back.
        if (launcherReady) prefs.edit { putBoolean(SETUP_DONE, true) }
        // Android's share sheet lists Linux only while it's installed; ShareInActivity's alias starts off
        scope.launch {
            bootstrap.state.collect { state ->
                when (state) {
                    LinuxState.Installed -> ShareInActivity.listedInShareSheet(context, true)
                    LinuxState.NotInstalled, LinuxState.Removing -> ShareInActivity.listedInShareSheet(context, false)
                    else -> Unit
                }
            }
        }
        themes.loadPalette()
        style.onExternalChange = { old, new ->
            val changed = new.changed(old)
            if (Style.THEME.key in changed || Style.BACKGROUND.key in changed) scope.launch { themes.followStyle() }
        }
        scope.launch {
            snapshotFlow { style.style[Style.TERMINAL_FONT] to style.style[Style.TERMINAL_TEXT] }.drop(1).collect { terminalFont.write() }
        }
        scope.launch {
            snapshotFlow { style.style[Style.FONT] }.drop(1).collect { launcherFont.apply() }
        }
        scope.launch { followWindowScale() }
        scope.launch { reportWallpaperProblems() }
        androidApps.iconsFirst = {
            usage.recent.take(20).filter { it.startsWith("a:") }.mapTo(HashSet()) { it.substringAfter(':') } + widgets.shortcuts.items.mapNotNull(::androidKeyOf)
        }
        androidApps.iconPack = style.style[Style.ICON_PACK]
        scope.launch {
            snapshotFlow { style.style[Style.ICON_PACK] }.drop(1).collect { androidApps.iconPack = it }
        }
        androidApps.start()
        keyboard.onShortcut = { code ->
            when (code) {
                KeyEvent.KEYCODE_ENTER -> true.also { terminal(null, "Terminal") }
                KeyEvent.KEYCODE_W -> wm.focused?.let { wm.close(it) } != null
                else -> false
            }
        }
        wm.created = { window -> if (followsTerminalFont(window.appId)) terminalFont.track(window) }
        wm.focusGained = { window -> wm.zoom(window, terminalFont.catchUp(window)) }
        wm.openAppWindow = { handle ->
            // Recents shows the activity's manifest label, not the task description's: hence the aliases in the manifest.
            val window = wm.windowByHandle(handle)
            val name = window?.let { displayName(it.appId, it.title) }
            openWindowTask(name, agentOf(window?.appId.orEmpty(), name), "omarchy://window/$handle")
        }
    }

    private fun openWindowTask(
        name: String?,
        agent: Agent?,
        uri: String,
    ) {
        if (desk.openWindow(uri)) return
        val activity =
            when (name) {
                "Terminal" -> "TerminalWindow"
                OMATERMINAL_COMMAND -> "OmaterminalWindow"
                "btop" -> "BtopWindow"
                else -> agent?.windowAlias ?: "LinuxWindowActivity"
            }
        InstantActivity.startInstantly(
            context,
            Intent()
                .setClassName(context, "dev.omalauncher.$activity")
                .setData(uri.toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
        )
    }

    fun start() {
        if (started) return
        started = true
        if (ScreenAgent.declared(context) && !ScreenAgent.enabled(context)) screenApps.forget()
        desk
        scope.launch {
            withContext(Dispatchers.IO) {
                launcherFiles.sync()
                agents.load()
            }
            if (bootstrap.wanted) scope.launch { linuxApps.refresh() } else linuxApps.listed = true
            widgets.start()
            themes.load()
            style.start()
            if (launcherReady) scope.launch { themes.ensureReleaseRetrying() }
            when {
                !bootstrap.wanted -> bootstrap.run()
                linuxStopped && bootstrap.installedWhileStopped() -> Unit
                else -> {
                    if (linuxStopped) {
                        saveStopped(false)
                        proot.stopped = false
                    }
                    runLinux { bootstrap.run() }
                }
            }
        }
    }

    fun finishWelcome() {
        prefs.edit { putBoolean(SETUP_DONE, true) }
        launcherReady = true
        scope.launch { themes.ensureReleaseRetrying() }
    }

    fun installLinux(agents: List<Agent>) = runLinux { bootstrap.install(agents) }

    fun retryLinux() = if (linuxStopped) startLinux() else runLinux { bootstrap.run() }

    fun cancelLinux() {
        val install = linuxJob
        if (!bootstrap.cancel()) return
        linuxJob =
            scope.launch {
                install?.cancel()
                withContext(Dispatchers.IO) { proot.killAll() }
                install?.join()
                bootstrap.remove()
                setService(false)
            }
    }

    private fun runLinux(work: suspend () -> Unit) {
        if (linuxJob?.isActive == true) return
        linuxJob = scope.launch { withService(work) }
    }

    private suspend fun withService(work: suspend () -> Unit) {
        setService(true)
        withContext(Dispatchers.IO) {
            if (!prepared) {
                proot.prepare()
                prepared = true
            }
        }
        work()
        if (bootstrap.isInstalled) onLinuxReady() else setService(false)
    }

    fun stopLinux() {
        if (linuxStopped || !bootstrap.isInstalled) return
        saveStopped(true)
        val before = linuxJob
        linuxJob =
            scope.launch {
                before?.join()
                haltLinux()
                setService(false)
            }
    }

    fun switchSystem(system: String) {
        if (system == proot.system) return
        val before = linuxJob
        linuxJob =
            scope.launch {
                before?.join()
                if (linux) haltLinux()
                setService(false)
                LinuxSystems.choose(context, system)
                val home = context.packageManager.getLaunchIntentForPackage(context.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                if (home != null) context.startActivity(home)
                android.os.Process.killProcess(android.os.Process.myPid())
            }
    }

    private suspend fun haltLinux() {
        linux = false
        widgets.linuxChanged(false)
        audio.stop()
        micBridge.stop()
        sessionBus.stop()
        services.stop()
        computerLink.linuxChanged(false)
        deviceSync.linuxChanged(false)
        withContext(Dispatchers.IO) { proot.stop() }
    }

    var switchingEngine by mutableStateOf(false)
        private set

    fun switchEngine(toBurrow: Boolean) {
        if (!linux || switchingEngine || linuxStopped || toBurrow == proot.burrow) return
        switchingEngine = true
        val before = linuxJob
        linuxJob =
            scope.launch {
                before?.join()
                haltLinux()
                proot.stopped = false
                withContext(Dispatchers.IO) { proot.switchEngine(toBurrow) }
                switchingEngine = false
                withService { bootstrap.run() }
            }
    }

    fun renameLinuxUser(name: String) {
        if (!linux || switchingEngine || linuxStopped || name == proot.account.name || !LinuxAccount.valid(name)) return
        val before = linuxJob
        linuxJob =
            scope.launch {
                before?.join()
                haltLinux()
                proot.stopped = false
                withContext(Dispatchers.IO) { runCatching { proot.account.create(name) } }.onFailure { Log.e(TAG, "the user keeps the name", it) }
                withService { bootstrap.run() }
            }
    }

    fun startLinux() {
        if (!linuxStopped) return
        saveStopped(false)
        val before = linuxJob
        linuxJob =
            scope.launch {
                before?.join()
                proot.stopped = false
                withService { bootstrap.run() }
            }
    }

    fun removeLinux() {
        if (!bootstrap.isInstalled || linuxJob?.isActive == true) return
        linuxJob =
            scope.launch {
                linux = false
                launcherFont.forget()
                widgets.linuxChanged(false)
                audio.stop()
                micBridge.stop()
                sessionBus.stop()
                services.stop()
                computerLink.linuxChanged(false)
                deviceSync.linuxChanged(false)
                withContext(Dispatchers.IO) { proot.killAll() }
                bootstrap.remove()
                proot.forgetEngine()
                withContext(Dispatchers.IO) {
                    updates.forget()
                    agents.load()
                }
                gpu.turnOff()
                linuxApps.clear()
                setService(false)
                saveStopped(false)
                proot.stopped = false
            }
    }

    private fun setService(on: Boolean) {
        // Android 12+ refuses a foreground service started from the background; the work then goes on without it.
        runCatching { LinuxService.set(context, on) }.onFailure { Log.w(TAG, "cannot start the service", it) }
    }

    private fun syncGuest() {
        if (linux) provisioner.sync()
    }

    private var servicesStarted = false

    private suspend fun onLinuxReady() {
        if (linux) return
        if (!servicesStarted) {
            servicesStarted = true
            updateOutput()
            val clipboard = AndroidClipboard(context, guestImages, server::clipboardChanged)
            synchronized(server) { server.selection.system = clipboard }
            context.registerComponentCallbacks(
                object : ComponentCallbacks {
                    private var night = context.resources.configuration.uiMode

                    override fun onConfigurationChanged(newConfig: Configuration) {
                        updateOutput()
                        if (newConfig.uiMode == night) return
                        night = newConfig.uiMode
                        followAndroidTheme()
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onLowMemory() = Unit
                },
            )
            withContext(Dispatchers.IO) {
                VideoDecoder.start(proot.runtimeDir)
                SoundCard.start(proot.runtimeDir)
                LinuxCamera.start(context, proot.runtimeDir)
                proot.showDevices(LinuxCamera.lenses.map { it.device })
                server.start()
                proot.procShim.start()
                openBridge.start()
                phoneBridge.start()
                gamepads.start()
                dns.start()
            }
        } else {
            terminalFont.write()
        }
        linux = true
        ChildProcesses.unlimit(context)
        scope.launch { launcherFont.apply() }
        scope.launch { refreshApps() }
        themes.renderGuest()
        withContext(Dispatchers.IO) {
            provisioner.sync()
            audio.start()
            micBridge.start()
            batteryFiles.start()
            sessionBus.start()
            services.start()
            synchronized(server) { server.input.setKeymap(proot.keymap.path) }
            agents.load()
        }
        widgets.linuxChanged(true)
        computerLink.linuxChanged(true)
        deviceSync.linuxChanged(true)
        refreshApps()
        withContext(Dispatchers.IO) { updates.load() }
        scope.launch {
            bootstrap.runBacklog()
            followLanguage()
            sessionBus.start()
            if (gpuKnown) sessionBus.startWindows()
            followAndroidTheme()
            updates.check()
        }
        scope.launch {
            gpuKnown = false
            gpu.recheck()
            gpuKnown = true
            sessionBus.startWindows()
        }
    }

    private var gpuKnown = false

    fun followLanguage() {
        if (!linux) return
        val wanted = dev.omalauncher.ui.desk.DeskPrefs(context).language.takeIf { it.isNotEmpty() }?.let(java.util.Locale::forLanguageTag) ?: android.os.LocaleList.getDefault()[0]
        scope.launch(Dispatchers.IO) { runCatching { proot.locale.follow(wanted.toLanguageTag(), wanted.country) } }
    }

    private fun followAndroidTheme() {
        if (!linux) return
        scope.launch(Dispatchers.IO) {
            syncGuest()
            appearance.apply()
        }
    }

    fun setGpu(on: Boolean) {
        if (!linux) return
        if (on) scope.launch { gpu.turnOn() } else gpu.turnOff()
    }

    fun checkUpdates() {
        if (linux) scope.launch { updates.check(force = true) }
        launcherUpdates.check(force = true)
    }

    fun updateSystem() {
        scope.launch {
            updates.updateAll()
            refreshApps()
        }
    }

    private suspend fun followWindowScale() =
        snapshotFlow { style.style[Style.WINDOW_SCALE] }.drop(1).collect {
            if (servicesStarted) {
                updateOutput()
            }
        }

    var monitor: DisplayMetrics? = null
        @MainThread
        set(value) {
            field = value
            if (servicesStarted) updateOutput()
        }

    private fun updateOutput() {
        val phone = context.resources.displayMetrics
        val metrics = monitor ?: phone
        val mmPerPx = 25.4f / metrics.xdpi
        val factor = if (monitor == null) windowScale(metrics.density, style.style[Style.WINDOW_SCALE]) else outputScale(metrics) * monitorZoom
        server.updateOutput(
            OutputInfo(
                metrics.widthPixels,
                metrics.heightPixels,
                factor,
                (metrics.widthPixels * mmPerPx).toInt(),
                (metrics.heightPixels * mmPerPx).toInt(),
            ),
        )
        wm.outputChanged()
        terminalFont.update(phone.density, context.resources.configuration.fontScale, if (monitor == null) server.output.scale else outputScale(phone), phone.widthPixels)
    }

    var monitorZoom = 1f
        set(value) {
            if (field == value) return
            field = value
            if (servicesStarted) updateOutput()
        }

    /** wl_output scales are integers. */
    private fun outputScale(metrics: DisplayMetrics) =
        metrics.density
            .toInt()
            .coerceIn(1, 4)

    fun retryUpdates() {
        if (linux) scope.launch { bootstrap.runBacklog() }
    }

    private var screens = 0

    fun screenStarted() {
        if (screens++ == 0) proot.procShim.setActive(true)
        if (linux) scope.launch { updates.check() }
    }

    fun screenStopped() {
        screens = (screens - 1).coerceAtLeast(0)
        if (screens == 0) proot.procShim.setActive(false)
    }

    val appsListed get() = androidApps.listed && linuxApps.listed && widgets.allLoaded

    fun installMissing(apps: List<MissingApp>) {
        scope.launch {
            missingApps.install(apps)
            widgets.recheckDependencies()
            refreshApps()
        }
    }

    suspend fun refreshApps() {
        if (linux) linuxApps.refresh()
    }

    fun uninstall(
        app: LinuxApp,
        removal: AppRemoval,
    ) {
        val sameRemoval = linuxApps.removals.filterValues { it == removal }.keys + app.id
        scope.launch {
            val removed =
                when (removal) {
                    is AppRemoval.Package -> pacman.remove(removal.name)
                    is AppRemoval.Program -> withContext(Dispatchers.IO) { removal.file.delete() }
                    is AppRemoval.Entry -> withContext(Dispatchers.IO) { removal.file.delete() }
                }
            refreshApps()
            if (!removed) {
                Toast.makeText(context, context.getString(R.string.linux_app_uninstall_failed, app.name), Toast.LENGTH_LONG).show()
                return@launch
            }
            val listed = linuxApps.apps.mapTo(HashSet()) { it.id }
            for (id in sameRemoval - listed) widgets.shortcuts.removeLinux(id)
        }
    }

    fun shortcutIcon(
        shortcut: Shortcut,
        mono: Boolean,
    ): ImageBitmap? {
        if (shortcut.isStore) return storeIcon(mono)
        androidKeyOf(shortcut)?.let { return if (mono) androidApps.masks[it] else androidApps.icons[it] }
        shortcut.owl?.let { file -> return widgets.specs.app(file)?.let { owlIcon(it, mono) } }
        val id = shortcut.linux?.id ?: return null
        return linuxApps.icon(id, mono)
    }

    val storeLabel get() = context.getString(R.string.store_apps_title)

    private data class StoreLook(
        val accent: Int,
        val plate: Int,
        val mark: Int,
        val pixel: Boolean,
    )

    private var storeIcons by mutableStateOf<Pair<StoreLook, Pair<ImageBitmap, ImageBitmap>>?>(null)

    private var storeIconsAsked: StoreLook? = null

    @MainThread
    fun storeIcon(mono: Boolean): ImageBitmap? {
        val drawn = storeIcons
        val wanted = StoreLook(Palette.accent.toArgb(), Palette.surface.toArgb(), (Palette.named("bright_magenta") ?: Palette.accent).toArgb(), LauncherStyle.pixelIcons)
        if (drawn?.first != wanted && storeIconsAsked != wanted) {
            storeIconsAsked = wanted
            scope.launch {
                val icons = withContext(Dispatchers.Default) { drawStoreIcons(wanted) } ?: return@launch
                if (storeIconsAsked == wanted) storeIcons = wanted to icons
            }
        }
        val icons = drawn?.second ?: return null
        return if (mono) icons.second else icons.first
    }

    private fun drawStoreIcons(look: StoreLook): Pair<ImageBitmap, ImageBitmap>? {
        val size = (52 * context.resources.displayMetrics.density).toInt()
        if (look.pixel) {
            val tile = pixelTile(PixelIcons.named(context, "app-store") ?: return null, size, look.plate, mapOf('m' to look.accent, 'k' to look.mark))
            return tile.asImageBitmap() to bitmapMask(tile).asImageBitmap()
        }
        val icon = decodeSvgIcon(storeSvg(look.plate), size, look.accent) ?: return null
        val bag = decodeSvgIcon(STORE_BAG_SVG, size, look.accent) ?: return null
        return icon.asImageBitmap() to bitmapMask(bag).asImageBitmap()
    }

    private val owlIcons = mutableStateMapOf<Pair<String, Int>, Pair<ImageBitmap, ImageBitmap>>()

    private val owlIconsAsked = ConcurrentHashMap.newKeySet<Pair<String, Int>>()

    fun owlIcon(
        spec: WidgetSpec,
        mono: Boolean,
    ): ImageBitmap? {
        val program = spec.program ?: return null
        val key = program.iconKey ?: return null
        val accent = Palette.accent.toArgb()
        val drawn =
            owlIcons[key to accent] ?: run {
                if (owlIconsAsked.add(key to accent)) {
                    scope.launch {
                        val icon = withContext(Dispatchers.Default) { drawOwlIcon(program, accent) } ?: return@launch
                        owlIcons[key to accent] = icon
                        owlIcons.keys.removeAll { it.first == key && it.second != accent }
                        owlIconsAsked.removeAll { it.first == key && it.second != accent }
                    }
                }
                owlIcons.entries.firstOrNull { it.key.first == key }?.value
            }
        return if (mono) drawn?.second else drawn?.first
    }

    suspend fun drawOwlIcons(specs: List<WidgetSpec>) {
        val accent = Palette.accent.toArgb()
        val programs = specs.mapNotNull { it.program }.filter { p -> p.iconKey.let { it != null && owlIconsAsked.add(it to accent) } }
        val drawn = withContext(Dispatchers.Default) { programs.map { p -> async { p.iconKey!! to drawOwlIcon(p, accent) } }.awaitAll() }
        for ((key, icon) in drawn) if (icon != null) owlIcons[key to accent] = icon
    }

    private fun drawOwlIcon(
        program: Program,
        accent: Int,
    ): Pair<ImageBitmap, ImageBitmap>? {
        val size = (52 * context.resources.displayMetrics.density).toInt()
        val image = program.iconImage
        val bmp = if (image != null) decodeImageIcon(image, size) else decodeSvgIcon(program.icon!!, size, accent)
        return bmp?.let { it.asImageBitmap() to bitmapMask(it).asImageBitmap() }
    }

    fun shortcutLabel(shortcut: Shortcut) =
        storeLabel.takeIf { shortcut.isStore }
            ?: androidKeyOf(shortcut)?.let { androidApps.labels[it] }
            ?: shortcut.owl?.let { widgets.specs.app(it)?.name }
            ?: shortcut.label

    fun hasDot(shortcut: Shortcut) =
        shortcut.component?.let { NotificationDots.has(it.packageName, shortcut.profile) }
            ?: shortcut.androidShortcut?.let { NotificationDots.has(it.packageName, shortcut.profile, it.id) }
            ?: false

    private fun androidKeyOf(shortcut: Shortcut) =
        shortcut.component?.let { androidApps.pinned(it, shortcut.profile)?.key ?: androidAppKey(it, shortcut.profile) }
            ?: shortcut.androidShortcut?.let { androidShortcutKey(it, shortcut.profile) }

    private val launchedNames = ConcurrentHashMap<String, String>()

    private val launchedAgents = ConcurrentHashMap<String, Agent>()

    private fun followsTerminalFont(appId: String) =
        when {
            appId == "foot" -> true
            launchedNames.containsKey(appId) -> !terminalFont.hasOwnSize(appId)
            appId.startsWith(TerminalTiles.APP_ID_PREFIX) -> !terminals.hasOwnFont(appId)
            else -> false
        }

    fun terminal(
        command: String?,
        name: String,
        agent: Agent? = null,
        builtIn: Boolean = builtInTerminal,
    ) {
        if (!linux) {
            openSettings(SettingsPage.Linux)
            return
        }
        if (builtIn) {
            val runs = agent ?: AGENTS.firstOrNull { it.name == name }
            val window = terminalWindows.add(command, name, runs, terminalFont.sizeOf(command))
            openWindowTask(name, runs, "omarchy://${TerminalWindows.HOST}/${window.id}")
            return
        }
        val slug = if (agent == null || agent.name == name) name else "${agent.bin} $name"
        val appId = "omarchy." + slug.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
        launchedNames[appId] = name
        if (agent != null) launchedAgents[appId] = agent
        val args = command?.let { " -e bash -c " + shellQuote(it) }.orEmpty()
        launch("foot --app-id=$appId${terminalFont.optionFor(appId, command)}$args")
    }

    val builtInTerminal get() = style.style[Style.TERMINAL_BUILT_IN] && TerminalLibrary.available

    val linuxWindowShown = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    fun opensBuiltInTerminal(app: LinuxApp) =
        linux && if (app.exec == OMATERMINAL_COMMAND) TerminalLibrary.available else builtInTerminal && (app.terminal || app.exec == TERMINAL_COMMAND)

    private fun openOmaterminal() = terminal(null, OMATERMINAL_COMMAND, builtIn = TerminalLibrary.available)

    fun open(shortcut: Shortcut) {
        shortcut.linux?.let { pinned -> launch(linuxApps.apps.firstOrNull { it.id == pinned.id } ?: pinned) }
        shortcut.component?.let { c -> androidApps.pinned(c, shortcut.profile)?.let(androidApps::open) ?: androidApps.open(c, shortcut.profile) }
        shortcut.androidShortcut?.let { androidApps.open(it, shortcut.profile) }
        shortcut.owl?.let(::openOwlApp)
        if (shortcut.isStore) openAppStore()
    }

    fun launch(app: LinuxApp) {
        if (app.exec == FILES_COMMAND) return openFiles()
        if (app.exec == EDIT_COMMAND) return edit()
        if (app.exec == VOICE_COMMAND) return openAuthorVoice()
        if (app.exec == ASSISTANT_COMMAND) return openAssistant()
        if (app.exec == OMATERMINAL_COMMAND) return openOmaterminal()
        if (app.terminal) return terminal(app.exec, app.name)
        if (app.exec == TERMINAL_COMMAND && builtInTerminal) return terminal(null, app.name)
        // Single-instance apps exit on a second launch, showing nothing. Quickshell apps (App Finder) all share the
        // app_id org.quickshell; their window title is their name.
        wm.appWindows
            .firstOrNull { (it.appId.isNotEmpty() && app.matches(it.appId)) || it.title.equals(app.name, ignoreCase = true) }
            ?.let { if (bringToFront(it) || showAgain(it)) return }
        launchApp(app.exec)
    }

    private fun taskOf(window: XdgToplevel): ActivityManager.AppTask? {
        val handle = wm.handleOf(window) ?: return null
        return context.getSystemService(ActivityManager::class.java).appTasks.firstOrNull {
            runCatching { it.taskInfo?.baseIntent?.data?.lastPathSegment }.getOrNull() == handle
        }
    }

    private fun bringToFront(window: XdgToplevel): Boolean = taskOf(window)?.let { task -> runCatching { task.moveToFront() }.isSuccess } ?: false

    private fun showAgain(window: XdgToplevel): Boolean {
        wm.openAppWindow(wm.handleOf(window) ?: return false)
        return true
    }

    fun leavePhone(window: XdgToplevel) {
        taskOf(window)?.let { task -> runCatching { task.finishAndRemoveTask() } }
    }

    private fun focusLinux(app: String) {
        val window = wm.appWindows.lastOrNull { linuxApps.apps.firstOrNull { a -> a.matches(app) }?.matches(it.appId) ?: it.appId.equals(app, true) } ?: return
        if (desk.shows(window)) wm.activated(window) else taskOf(window)?.moveToFront()
    }

    fun displayName(
        appId: String,
        title: String,
    ): String {
        launchedNames[appId]?.let { return it }
        linuxApps.apps.firstOrNull { it.matches(appId) }?.let { return it.name }
        return title.ifEmpty { appId.ifEmpty { context.getString(R.string.home_linux_window) } }
    }

    fun agentOf(
        appId: String,
        name: String?,
    ): Agent? = launchedAgents[appId] ?: AGENTS.firstOrNull { it.name == name }

    fun iconNamed(name: String): ImageBitmap? = linuxApps.apps.firstOrNull { it.name == name }?.let { linuxApps.icon(it.id, mono = false) }

    fun openSettings(
        page: SettingsPage = SettingsPage.Settings,
        homePage: Int? = null,
    ) {
        InstantActivity.startInstantly(context, SettingsActivity.intent(context, page, homePage))
    }

    fun openAppStore() = openSettings(SettingsPage.AppStore, widgets.activePage)

    fun openOwlApp(name: String) {
        if (widgets.isApp(name)) InstantActivity.startInstantly(context, OwlAppActivity.intent(context, name))
    }

    fun openRecents() {
        InstantActivity.startInstantly(context, RecentsActivity.intent(context))
    }

    fun openVoice() = if (assistant.replacesVoice) openAssistant() else openAuthorVoice()

    val voiceActivity: Class<*> get() = if (assistant.replacesVoice) AssistantActivity::class.java else VoiceActivity::class.java

    private fun openAuthorVoice() = InstantActivity.startInstantly(context, Intent(context, VoiceActivity::class.java))

    private fun openAssistant() = InstantActivity.startInstantly(context, Intent(context, AssistantActivity::class.java))

    fun backToVoice() {
        InstantActivity.startInstantly(context, VoiceActivity.back(context))
    }

    fun editByVoice(spec: WidgetSpec) {
        val intent = if (assistant.replacesVoice) AssistantActivity.edit(context, spec.file.name) else VoiceActivity.edit(context, spec.file.name)
        InstantActivity.startInstantly(context, intent)
    }

    fun openFiles(path: String? = null) {
        if (desk.openFiles(path)) return
        InstantActivity.startInstantly(context, Intent(context, FilesActivity::class.java).putExtra(FilesActivity.EXTRA_PATH, path))
    }

    fun openFile(
        path: String,
        file: File,
    ) {
        InstantActivity.startInstantly(context, OpenFileActivity.intent(context, path, file))
    }

    var returningLink: ReturningLink? = null
        private set

    private fun openLink(
        url: String,
        openedBy: List<Int>,
    ) {
        scope.launch {
            val from = openedBy.firstNotNullOfOrNull { pid -> wm.appWindows.firstOrNull { it.client.pid == pid } }?.appId
            val link = from?.let { withContext(Dispatchers.IO) { returningLink(url, ownSchemes(it, proot.rootfs, proot.applications)) } }
            val browser = link?.let { AuthTabActivity.browser(context) }
            if (browser != null) {
                returningLink = link
                if (!desk.openAuthTab(browser, url)) context.startActivity(Intent(context, AuthTabActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else if (!desk.openLink(url) && !context.openUrl(url)) {
                Log.w(TAG, "no browser for ${LogText.url(url)}")
            }
        }
    }

    fun linkReturned(answer: Uri) = launchApp("xdg-open " + shellQuote(answer.toString()))

    fun edit(
        path: String? = null,
        done: String? = null,
    ) {
        InstantActivity.startInstantly(context, EditorActivity.intent(context, path, done))
    }

    fun launch(
        command: String,
        onExit: () -> Unit = {},
    ) = start(command, keepChildren = false, onExit)

    /** Some apps' commands only start the app and exit. */
    fun launchApp(command: String) = start(command, keepChildren = true) {}

    private fun start(
        command: String,
        keepChildren: Boolean,
        onExit: () -> Unit,
    ) {
        if (!linux) {
            openSettings(SettingsPage.Linux)
            onExit()
            return
        }
        val name = LogText.command(command)
        Log.i(TAG, "launch: $name")
        thread(name = "guest-launch", isDaemon = true) {
            var lines = 0
            val code =
                runCatching {
                    proot.run("exec $command", keepChildren, localized = true) {
                        lines++
                        if (BuildConfig.DEBUG) Log.i(TAG, "[${command.take(24)}] $it")
                    }
                }.getOrElse { -1 }
            Log.i(TAG, "exited $code: $name, $lines lines of output")
            onExit()
        }
    }

    companion object {
        private const val TAG = "runtime"
        private const val SETUP_DONE = "setup_done"
        private const val LINUX_STOPPED = "linux_stopped"
    }
}

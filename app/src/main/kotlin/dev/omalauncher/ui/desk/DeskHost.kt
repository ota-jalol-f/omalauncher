package dev.omalauncher.ui.desk

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.InputDevice
import android.view.inputmethod.InputMethodManager
import android.view.Display
import androidx.core.net.toUri
import dev.omalauncher.DeskActivity
import dev.omalauncher.Runtime
import dev.omalauncher.AuthTabActivity
import dev.omalauncher.desk.input.HardwareKeyboard
import dev.omalauncher.desk.shell.DeskProtocol
import dev.omalauncher.desk.shell.ShellLink
import dev.omalauncher.linux.ChildProcesses
import dev.omalauncher.ui.CursorLook
import dev.omalauncher.ui.desk.chrome.Glyph
import dev.omalauncher.ui.terminal.TerminalWindows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlin.concurrent.thread

class DeskHost(
    val context: Context,
    val runtime: Runtime,
) : DisplayManager.DisplayListener {
    val prefs = DeskPrefs(context)
    val monitorMode = MonitorMode(this)
    val shell = ShellLink()
    val strings = DeskStrings(context, prefs)
    val apps = DeskApps(context, runtime, strings)
    val sound = DeskSound(context, shell, prefs, strings, { monitor()?.name }, { soundChanged() }, { screen?.volumeChanged() })
    val wallpapers = DeskWallpapers(context, runtime, prefs)
    val agent = DeskAgent(this)
    val network = DeskNetwork(context) { screen?.networkChanged() }
    val bluetooth = DeskBluetooth(context) { screen?.bluetoothChanged() }
    val privacy = DeskPrivacy(context) { screen?.privacyChanged() }
    val defaults by lazy { dev.omalauncher.linux.LinuxDefaults(runtime.proot, runtime::launchApp) }
    private val mouse = DeskMouse({ screen }, { prefs.mouseSpeed }) { prefs.mouseAcceleration }
    val starter = dev.omalauncher.desk.shell.ShellStarter(context, shell) { main.post { starterChanged() } }
    val serviceChanges = kotlinx.coroutines.flow.MutableStateFlow(0)
    val screenshots = Screenshots(this)
    var pending: Intent? = null
    var parked: ParkedWindows? = null
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val displays = context.getSystemService(DisplayManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    @Volatile var screen: DeskScreen? = null
        set(value) {
            field = value
            runtime.monitorZoom = prefs.windowScale / 100f
            runtime.monitor = value?.context?.resources?.displayMetrics
            applyPowerKey()
            applyKeyboards()
            monitorMode.apply()
        }
    var activity: DeskActivity? = null
    private val hardware = HardwareKeyboard { activity?.hardwareKey(it) ?: screen?.key(it) }
    private var screensaverChanged = false
    private val settingsWorker = java.util.concurrent.Executors.newSingleThreadExecutor()

    init {
        context.getSystemService(android.hardware.input.InputManager::class.java).registerInputDeviceListener(
            object : android.hardware.input.InputManager.InputDeviceListener {
                override fun onInputDeviceAdded(id: Int) = applyKeyboards()

                override fun onInputDeviceRemoved(id: Int) = Unit

                override fun onInputDeviceChanged(id: Int) = Unit
            },
            android.os.Handler(android.os.Looper.getMainLooper()),
        )
        runtime.wm.asked = { window, what -> contentOf(window)?.asked(what) != null }
        runtime.services.trayChanged = { screen?.showTray() }
        runtime.screenShare.monitor = {
            screen?.let { s ->
                val mode = s.display.mode
                dev.omalauncher.linux.ScreenShare.Monitor(s.display.displayId, mode.physicalWidth, mode.physicalHeight, shell)
            }
        }
        runtime.screenShare.ask = { app, answer -> screen?.askShare(app, answer) ?: answer(false) }
        runtime.screenShare.sharing = { on -> screen?.sharingChanged(on) }
        runtime.wm.activated = { window -> screen?.run { windows.firstOrNull { (it.content as? LinuxContent)?.toplevel === window }?.let(::focus) } }
        runtime.server.input.run {
            cursorChanged = { cursor ->
                val look = CursorLook.of(cursor, runtime.server.output.factor)
                main.post { screen?.cursorChanged(look) }
            }
            dragChanged = { icon ->
                val picture = icon?.let { CursorLook.picture(it, runtime.server.output.factor) }
                main.post { screen?.carry(picture) }
            }
            lockChanged = { on -> main.post { screen?.windows?.forEach { (it.content as? LinuxContent)?.locked(on) } } }
        }
        displays.registerDisplayListener(this, main)
        context.getSystemService(InputManager::class.java).registerInputDeviceListener(
            object : InputManager.InputDeviceListener {
                override fun onInputDeviceAdded(id: Int) = applyKeyboards()

                override fun onInputDeviceRemoved(id: Int) = applyKeyboards()

                override fun onInputDeviceChanged(id: Int) {
                    screen?.languageChanged()
                }
            },
            main,
        )
        shell.listen {
            serviceChanges.value++
            activity?.shellChanged()
            if (shell.up && screen != null) applyScreensaver(true)
            monitorMode.apply()
            applyPowerKey()
            applyKeyboards()
            if (prefs.microphone.isNotEmpty()) sound.applyMicrophone()
            if (shell.up) settingsWorker.execute { if (!ChildProcesses.unlimit(context)) shell.putSetting("global", ChildProcesses.SETTING, ChildProcesses.UNLIMITED) }
        }
        shell.onPower = { powerPressed() }
        shell.onHardwareKey = hardware::key
        shell.onMouse = mouse::arrived
        applyPowerKey()
    }

    fun applyPowerKey() {
        settingsWorker.execute {
            val want = screen != null && prefs.powerKey == DeskPrefs.POWER_SCREEN
            if (want && shell.up) {
                if (!canWriteSecure()) shell.grant(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                if (!prefs.powerHeld) {
                    prefs.powerBefore = shell.setting("global", DeskProtocol.POWER_SETTING)
                    prefs.powerHeld = true
                }
                shell.powerKey(true, prefs.powerBefore)
            } else if (prefs.powerHeld) {
                val before = prefs.powerBefore
                val released =
                    if (shell.up) {
                        shell.powerKey(false, before)
                        shell.putSetting("global", DeskProtocol.POWER_SETTING, before) != null
                    } else {
                        canWriteSecure() && runCatching { android.provider.Settings.Global.putString(context.contentResolver, DeskProtocol.POWER_SETTING, before) }.isSuccess
                    }
                if (released) {
                    prefs.powerHeld = false
                    prefs.powerBefore = null
                }
            }
        }
    }

    private fun canWriteSecure() = context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) == android.content.pm.PackageManager.PERMISSION_GRANTED

    fun applyKeyboards() {
        if (shell.up) shell.holdKeyboards(screen != null)
        screen?.languageChanged()
    }

    private val inputMethods = context.getSystemService(InputMethodManager::class.java)

    private fun languages() = inputMethods.enabledInputMethodList.flatMap { inputMethods.getEnabledInputMethodSubtypeList(it, true) }.count { it.mode == "keyboard" && !it.isAuxiliary }

    private fun typing() =
        InputDevice.getDeviceIds().any { id ->
            InputDevice.getDevice(id)?.let { !it.isVirtual && it.isExternal && it.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC } == true
        }

    fun language(): String? {
        if (!shell.up || !typing() || languages() < 2) return null
        return inputMethods.currentInputMethodSubtype?.languageTag?.takeIf { it.isNotEmpty() }?.let { java.util.Locale.forLanguageTag(it).language.uppercase() }
    }

    fun nextLanguage() = shell.nextLanguage()

    private fun soundChanged() {
        screen?.windows?.forEach { (it.content as? SettingsContent)?.build() }
    }

    private fun powerPressed() {
        if (screen == null || prefs.powerKey != DeskPrefs.POWER_SCREEN) return
        if (!context.getSystemService(android.os.PowerManager::class.java).isInteractive) return
        activity?.powerPressed()
    }

    private fun starterChanged() {
        serviceChanges.value++
        activity?.shellChanged()
        screen?.windows?.forEach { (it.content as? SettingsContent)?.build() }
    }

    fun pairShell() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return
        activity?.askNotifications()
        starter.askForCode()
    }

    fun startShell(byUser: Boolean) {
        if (shell.up || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return
        if (starter.paired || !byUser) {
            starter.start()
        } else {
            activity?.askNotifications()
            starter.askForCode()
        }
    }

    fun monitor(): Display? =
        displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).firstOrNull { it.displayId != Display.DEFAULT_DISPLAY && !it.name.startsWith("oma-") }

    fun attachShell(binder: IBinder): IBinder {
        shell.attach(binder)
        return shell.token
    }

    override fun onDisplayAdded(displayId: Int) {
        activity?.monitorChanged()
        if (activity == null && prefs.openOnConnect && monitor()?.displayId == displayId) open()
    }

    override fun onDisplayRemoved(displayId: Int) {
        activity?.monitorChanged()
    }

    override fun onDisplayChanged(displayId: Int) = Unit

    fun open() {
        runCatching {
            context.startActivity(Intent(context, DeskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun openWindow(uri: String): Boolean {
        val s = screen ?: return false
        val parsed = uri.toUri()
        val id = parsed.lastPathSegment ?: return false
        when (parsed.host) {
            TerminalWindows.HOST -> {
                val terminal = runtime.terminalWindows[id] ?: return false
                val icon = apps.find(DeskApps.TERMINAL)?.icon ?: Glyph(Glyph.Kind.TERMINAL, s.style.text)
                val percent = prefs.scaleOf("t:" + terminal.name)
                s.addWindow(TerminalContent(s.ui, runtime, scope, terminal, icon, percent)).scalePercent = percent
            }
            else -> {
                val window = runtime.wm.windowByHandle(id) ?: return false
                s.windows.firstOrNull { (it.content as? LinuxContent)?.toplevel === window }?.let {
                    s.focus(it)
                    return true
                }
                val icon =
                    runtime.linuxApps.apps.firstOrNull { app -> app.matches(window.appId) }?.let { app -> apps.find("l:${app.id}")?.icon }
                        ?: Glyph(Glyph.Kind.WINDOWS, s.style.text)
                val size = window.fixedSize?.let { (w, h) -> s.linuxSize(w, h) }
                s.addWindow(LinuxContent(s.ui, runtime, scope, window, icon), size?.first ?: 0, size?.second ?: 0)
            }
        }
        return true
    }

    fun openFiles(guest: String?): Boolean {
        if (screen == null) return false
        main.post { screen?.openFiles(guest) }
        return true
    }

    fun openLink(url: String): Boolean {
        val s = screen?.takeIf { shell.up } ?: return false
        s.openIntent(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE), listOf("-c", Intent.CATEGORY_BROWSABLE, "-d", url), url.toUri().host.orEmpty())
        return true
    }

    fun openAuthTab(
        browser: String,
        url: String,
    ): Boolean {
        val s = screen?.takeIf { shell.up } ?: return false
        s.openAndroid("a:$browser", listOf("-n", "${context.packageName}/${AuthTabActivity::class.java.name}"), url.toUri().host.orEmpty(), apps.androidIcon(browser))
        return true
    }

    private fun dev.omalauncher.linux.LinuxApp.matches(appId: String) = id.equals(appId, true) || wmClass?.equals(appId, true) == true || id.substringAfterLast('.').equals(appId, true)

    private fun contentOf(window: dev.omalauncher.wayland.XdgToplevel) = screen?.windows.orEmpty().firstNotNullOfOrNull { w -> (w.content as? LinuxContent)?.takeIf { it.toplevel === window } }

    fun shows(window: dev.omalauncher.wayland.XdgToplevel) = contentOf(window) != null

    fun exitDesk() {
        activity?.finish()
    }

    fun wallpaperPicked(ok: Boolean) {
        val s = screen ?: return
        if (ok) s.loadWallpaper() else s.showNotice(s.ui.getString(dev.omalauncher.R.string.desk_wallpaper_failed))
        s.windows.forEach { (it.content as? SettingsContent)?.build() }
    }

    fun tuningChanged() {
        activity?.tune()
    }

    fun phoneScreenChanged() {
        activity?.applyPhoneScreen()
    }

    fun applyScreensaver(desk: Boolean) {
        if (!shell.up) return
        val want = desk && prefs.noScreensaver && screen != null
        thread(name = "desk-screensaver") {
            if (want && !screensaverChanged) {
                if (prefs.savedScreensaver == null) prefs.savedScreensaver = SCREENSAVER_KEYS.joinToString(";") { "$it=" + (shell.setting("secure", it) ?: "") }
                SCREENSAVER_KEYS.forEach { shell.putSetting("secure", it, "0") }
                screensaverChanged = true
            } else if (!want && screensaverChanged) {
                prefs.savedScreensaver?.split(';')?.forEach { pair ->
                    val key = pair.substringBefore('=')
                    val value = pair.substringAfter('=', "")
                    if (key.isNotEmpty()) shell.putSetting("secure", key, value.ifEmpty { null })
                }
                prefs.savedScreensaver = null
                screensaverChanged = false
            }
        }
    }

    fun adbCommand(): String {
        val pkg = context.packageName
        return "adb shell \"" + ShellLink.command("\\$(pm path $pkg | cut -d: -f2)", "$pkg.adb", pkg) + " >/dev/null 2>&1 &\""
    }

    fun command(arg: String?): String {
        if (arg?.startsWith("pair ") == true) {
            starter.pair(arg.removePrefix("pair "))
            return "pairing"
        }
        if (arg == "startshell") {
            starter.start()
            return "starting"
        }
        if (arg == "starter") return "state ${starter.state} paired ${starter.paired} problem ${starter.problem} shell ${shell.up}"
        val s = screen ?: return "no desk; monitor ${monitor()?.name}; shell ${shell.up}"
        val parts = arg.orEmpty().trim().split(Regex("\\s+"), limit = 2)
        val rest = parts.getOrElse(1) { "" }
        val n = rest.split(Regex("\\s+")).mapNotNull { it.toFloatOrNull() }
        fun win() = s.windows.getOrNull(n.firstOrNull()?.toInt() ?: -1)
        when (parts[0]) {
            "", "state" -> Unit
            "open" -> s.apps.find(rest)?.let { s.launch(it) } ?: return "no app $rest"
            "at" -> s.moveTo(n[0], n[1])
            "move" -> s.move(n[0], n[1])
            "click" -> {
                if (n.size == 2) s.moveTo(n[0], n[1])
                s.click()
            }
            "dclick" -> {
                if (n.size == 2) s.moveTo(n[0], n[1])
                s.click()
                s.click()
            }
            "rclick" -> {
                if (n.size == 2) s.moveTo(n[0], n[1])
                s.click(dev.omalauncher.desk.input.Touchpad.BUTTON_SECONDARY)
            }
            "drag" -> {
                s.moveTo(n[0], n[1])
                s.button(dev.omalauncher.desk.input.Touchpad.BUTTON_PRIMARY, true)
                for (i in 1..12) s.moveTo(n[0] + (n[2] - n[0]) * i / 12, n[1] + (n[3] - n[1]) * i / 12)
                s.button(dev.omalauncher.desk.input.Touchpad.BUTTON_PRIMARY, false)
            }
            "scroll" -> s.scroll(0f, n[0])
            "keyboard" -> activity?.askKeyboard()
            "key" -> {
                val code = n[0].toInt()
                val meta = n.getOrNull(1)?.toInt() ?: 0
                val now = android.os.SystemClock.uptimeMillis()
                s.key(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_DOWN, code, 0, meta))
                s.key(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_UP, code, 0, meta))
            }
            "type" -> s.text(rest)
            "launchpad" -> s.toggleLaunchpad()
            "switch" -> {
                s.gesture(dev.omalauncher.desk.input.PadGesture.SWITCH_START)
                repeat((n.firstOrNull() ?: 1f).toInt() - 1) { s.gesture(dev.omalauncher.desk.input.PadGesture.SWITCH_NEXT) }
            }
            "switchend" -> s.gesture(dev.omalauncher.desk.input.PadGesture.SWITCH_END)
            "overview" -> s.openOverview()
            "desktop" -> s.showDesktop()
            "full" -> win()?.toggleFullscreen()
            "max" -> win()?.toggleMaximize()
            "min" -> win()?.minimize()
            "close" -> win()?.close()
            "focus" -> win()?.let { s.focus(it) }
            "back" -> s.back()
            "esc" -> s.key(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_ESCAPE))
            "dock" -> {
                prefs.dockSide = rest.ifEmpty { DeskPrefs.SIDE_RIGHT }
                s.rebuildChrome()
            }
            "docksize" -> {
                prefs.dockSize = n[0].toInt()
                s.resizeDock()
            }
            "mode" -> monitorMode.tryOut(rest)
            "keep" -> monitorMode.keep()
            "size" -> {
                prefs.uiScale = n[0].toInt()
                s.resizeDesk()
            }
            "wallpaper" -> {
                prefs.wallpaper = rest
                s.loadWallpaper()
            }
            "shot" -> if (rest == "screen") s.shootScreen() else s.openShotPicker(if (rest == "window") ShotPicker.Mode.WINDOW else ShotPicker.Mode.AREA)
            "hide" -> {
                prefs.dockAutoHide = rest != "off"
                s.rebuildChrome()
            }
            else -> return "unknown ${parts[0]}"
        }
        return s.state()
    }

    companion object {
        val SCREENSAVER_KEYS = listOf("screensaver_enabled", "screensaver_activate_on_sleep", "screensaver_activate_on_dock")
    }
}

package dev.omalauncher.ui.desk

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.BatteryManager
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.omalauncher.R
import dev.omalauncher.desk.input.Touchpad
import dev.omalauncher.ui.CursorLook
import dev.omalauncher.ui.desk.chrome.DeskMenu
import dev.omalauncher.ui.desk.chrome.DeskSlider
import dev.omalauncher.ui.desk.chrome.DeskStyle
import dev.omalauncher.ui.desk.chrome.Glyph
import dev.omalauncher.ui.desk.chrome.MenuItem
import dev.omalauncher.ui.desk.chrome.PointerView
import dev.omalauncher.wayland.CursorShape
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.concurrent.thread

@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class DeskScreen(
    val host: DeskHost,
    outer: Context,
    display: Display,
) : Presentation(outer, display) {
    lateinit var style: DeskStyle
    lateinit var ui: Context
        private set
    val prefs get() = host.prefs
    val apps get() = host.apps
    lateinit var root: FrameLayout
    private lateinit var wallpaper: ImageView
    private lateinit var layer: FrameLayout
    private lateinit var bar: LinearLayout
    private lateinit var appName: TextView
    private lateinit var fullLights: LinearLayout
    private lateinit var clock: TextView
    private lateinit var battery: TextView
    private lateinit var batteryGlyph: Glyph
    private lateinit var soundGlyph: Glyph
    private lateinit var networkView: ImageView
    private lateinit var bluetoothView: ImageView
    private lateinit var privacyView: TextView
    private lateinit var shareView: TextView
    private var volumeSlider: DeskSlider? = null
    private lateinit var language: TextView
    lateinit var dock: Dock
    private lateinit var pointer: PointerView
    private lateinit var snap: View
    private lateinit var tip: TextView
    private lateinit var notice: TextView
    private var menu: DeskMenu? = null
    private var launchpad: Launchpad? = null
    private var switcher: WindowPanel? = null
    private var overview: WindowPanel? = null
    private var shotPicker: ShotPicker? = null
    private var shotCard: ShotCard? = null
    val windows = ArrayList<DeskWindow>()
    private var cx = 0f
    private var cy = 0f
    private var buttons = 0
    private var downTime = 0L
    private var swallowed = 0
    private var pressedOutsideMenu: FloatArray? = null
    private var dockHeldUntil = 0L
    private var full: DeskWindow? = null
    private var barShown = true
    private var metaAlone = false
    private var hiddenForDesktop: List<DeskWindow> = emptyList()
    private var batteryLevel = -1
    private var charging = false
    private var batteryVolts = 0f
    private val batteryReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                c: Context,
                intent: Intent,
            ) {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                batteryLevel = if (level >= 0) level * 100 / scale else -1
                charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                batteryVolts = intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) / 1000f
                updateStatus()
            }
        }

    private val keyboard get() = host.runtime.keyboard
    private val keys = DeskKeys(this, host.runtime.keyboard)

    val barHeight get() = style.dp(24)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ui = deskContext(context, prefs.language)
        style = DeskStyle(ui, prefs.uiScale / 100f)
        apps.refresh()
        root =
            object : FrameLayout(ui) {
                override fun onSizeChanged(
                    w: Int,
                    h: Int,
                    oldw: Int,
                    oldh: Int,
                ) {
                    if (oldw > 0 && oldh > 0) post { screenResized(oldw, oldh) }
                }

                override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean {
                    if (e.deviceId != DESK_DEVICE && e.isFromSource(InputDevice.SOURCE_MOUSE)) realMouse(e)
                    return super.dispatchGenericMotionEvent(e)
                }

                override fun dispatchTouchEvent(e: MotionEvent): Boolean {
                    if (e.deviceId != DESK_DEVICE && e.isFromSource(InputDevice.SOURCE_MOUSE)) realMouse(e)
                    return super.dispatchTouchEvent(e)
                }
            }
        root.clipChildren = false
        wallpaper = ImageView(ui).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        root.addView(wallpaper, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        wallpaper.setOnClickListener { focusNone() }
        layer = FrameLayout(ui).apply { clipChildren = false }
        root.addView(layer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        buildChrome()
        pointer = PointerView(ui, style).apply { elevation = style.dp(100).toFloat() }
        root.addView(pointer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)
        loadWallpaper()
        dock.rebuild()
        root.post {
            cx = root.width / 2f
            cy = root.height / 2f
            pointer.moveTo(cx, cy)
            if (prefs.dockAutoHide) dock.hideNow()
            unpark()
        }
        ui.registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        themeWatch =
            host.scope.launch {
                androidx.compose.runtime.snapshotFlow { host.runtime.themes.backdrop?.path }.collect { loadWallpaper() }
            }
        appsWatch =
            host.scope.launch {
                androidx.compose.runtime.snapshotFlow { Triple(host.runtime.linuxReady, host.runtime.linuxApps.apps.toList(), host.runtime.linuxApps.icons.keys.toSet()) }
                    .drop(1)
                    .collect { dock.rebuild() }
            }
        tick()
        updateStatus()
        refreshApps { dock.rebuild() }
    }

    private fun buildChrome() {
        for (v in chromeViews) root.removeView(v)
        snap =
            View(ui).apply {
                background = style.round((style.accent and 0x00FFFFFF) or 0x33000000, 12f, style.accent)
                elevation = style.dp(30).toFloat()
                visibility = View.GONE
            }
        root.addView(snap, FrameLayout.LayoutParams(0, 0))
        bar = menuBar()
        root.addView(bar, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, barHeight))
        dock = Dock(this)
        root.addView(dock, dock.layoutParamsFor())
        tip =
            style.text("", 12f, style.text).apply {
                background = style.round(style.panelSolid, 6f, style.line)
                setPadding(style.dp(8), style.dp(5), style.dp(8), style.dp(5))
                elevation = style.dp(45).toFloat()
                visibility = View.GONE
            }
        root.addView(tip, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        notice =
            style.text("", 13f, style.text).apply {
                background = style.round(style.panelSolid, 10f, style.line)
                setPadding(style.dp(16), style.dp(10), style.dp(16), style.dp(10))
                elevation = style.dp(70).toFloat()
                visibility = View.GONE
                isSingleLine = false
                maxLines = 3
            }
        root.addView(notice, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = style.dp(44) })
        if (!::cards.isInitialized || cards.context !== ui) cards = NoteCards(this)
        root.addView(cards, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { setMargins(0, barHeight + style.dp(8), style.dp(10), 0) })
        chromeViews = listOf(snap, bar, dock, tip, notice, cards)
    }

    private var chromeViews: List<View> = emptyList()
    private var themeWatch: kotlinx.coroutines.Job? = null
    private var appsWatch: kotlinx.coroutines.Job? = null

    override fun onStop() {
        themeWatch?.cancel()
        appsWatch?.cancel()
        keys.active = false
        runCatching { ui.unregisterReceiver(batteryReceiver) }
        if (host.parked == null) host.parked = park()
        super.onStop()
    }

    private fun tick() {
        updateClock()
        root.postDelayed(::tick, 15_000)
    }

    private fun updateClock() {
        val now = Date()
        val locale = ui.resources.configuration.locales[0]
        clock.text = SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(locale, "EEEdMMM"), locale).format(now) + "   " + DateFormat.getTimeInstance(DateFormat.SHORT, locale).format(now)
    }

    fun loadWallpaper() {
        val key = prefs.wallpaper
        if (host.wallpapers.fileOf(key) == null) {
            wallpaper.setImageDrawable(host.wallpapers.painted(key))
            return
        }
        val w = ui.resources.displayMetrics.widthPixels
        thread(name = "desk-wallpaper") {
            val picture = host.wallpapers.picture(key, w)
            root.post { if (prefs.wallpaper == key) wallpaper.setImageDrawable(picture ?: host.wallpapers.painted(key)) }
        }
    }

    private fun menuBar(): LinearLayout {
        val b = LinearLayout(ui)
        b.gravity = Gravity.CENTER_VERTICAL
        b.setBackgroundColor(style.bar)
        b.elevation = style.dp(42).toFloat()
        b.setPadding(style.dp(8), 0, style.dp(8), 0)
        fullLights = DeskWindow.lights(this, { full?.close() }, { full?.minimize() }, { full?.toggleFullscreen() }, full = true)
        fullLights.setPadding(style.dp(6), 0, 0, 0)
        fullLights.visibility = if (full == null) View.GONE else View.VISIBLE
        b.addView(fullLights, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT))
        val logo = style.text(ui.getString(R.string.desk_brand), 13f, style.text, bold = true)
        logo.setPadding(style.dp(8), 0, style.dp(8), 0)
        style.hoverable(logo, 6f)
        logo.setOnClickListener { deskMenu(it) }
        b.addView(logo, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, style.dp(20)))
        appName = style.text("", 13f, style.text, bold = true)
        appName.setPadding(style.dp(8), 0, style.dp(8), 0)
        style.hoverable(appName, 6f)
        appName.setOnClickListener { appMenu(it) }
        b.addView(appName, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, style.dp(20)))
        b.addView(View(ui), LinearLayout.LayoutParams(0, 1, 1f))
        trayBox = LinearLayout(ui).apply { gravity = Gravity.CENTER_VERTICAL }
        b.addView(trayBox, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, style.dp(22)))
        showTray()
        shareView = style.text("● " + ui.getString(R.string.desk_share_on), 12f, 0xFFFF5A52.toInt(), bold = true)
        shareView.setPadding(style.dp(8), 0, style.dp(8), 0)
        style.hoverable(shareView, 6f)
        shareView.visibility = View.GONE
        shareView.setOnClickListener { v -> showMenu(listOf(MenuItem(ui.getString(R.string.desk_share_stop)) { host.runtime.screenShare.stopAll() }), anchorOf(v)) }
        b.addView(shareView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, style.dp(20)))
        privacyView = style.text("", 11f, style.text)
        privacyView.setPadding(style.dp(6), 0, style.dp(6), 0)
        style.hoverable(privacyView, 6f)
        privacyView.setOnClickListener { privacyMenu(it) }
        b.addView(privacyView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, style.dp(20)))
        privacyChanged()
        networkView = ImageView(ui)
        networkView.setPadding(style.dp(8), style.dp(2), style.dp(8), style.dp(2))
        style.hoverable(networkView, 6f)
        networkView.setOnClickListener { networkMenu(it) }
        b.addView(networkView, LinearLayout.LayoutParams(style.dp(32), style.dp(20)))
        networkChanged()
        bluetoothView = ImageView(ui)
        bluetoothView.setPadding(style.dp(8), style.dp(2), style.dp(8), style.dp(2))
        style.hoverable(bluetoothView, 6f)
        bluetoothView.setOnClickListener { bluetoothMenu(it) }
        b.addView(bluetoothView, LinearLayout.LayoutParams(style.dp(32), style.dp(20)))
        bluetoothChanged()
        val sound = ImageView(ui)
        soundGlyph = Glyph(Glyph.Kind.SOUND, style.text)
        sound.setImageDrawable(soundGlyph)
        volumeChanged()
        sound.contentDescription = ui.getString(R.string.desk_settings_sound)
        sound.setPadding(style.dp(8), style.dp(2), style.dp(8), style.dp(2))
        style.hoverable(sound, 6f)
        sound.setOnClickListener { soundMenu(it) }
        b.addView(sound, LinearLayout.LayoutParams(style.dp(32), style.dp(20)))
        language = style.text("", 12f, style.text, bold = true)
        language.setPadding(style.dp(8), 0, style.dp(8), 0)
        style.hoverable(language, 6f)
        language.setOnClickListener { host.nextLanguage() }
        b.addView(language, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, style.dp(20)))
        languageChanged()
        battery = style.text("", 12.5f, style.text)
        batteryGlyph = Glyph(Glyph.Kind.BATTERY, style.text).apply { setBounds(0, 0, style.dp(20), style.dp(20)) }
        battery.setCompoundDrawables(batteryGlyph, null, null, null)
        battery.compoundDrawablePadding = style.dp(4)
        battery.setPadding(style.dp(8), 0, style.dp(8), 0)
        style.hoverable(battery, 6f)
        battery.setOnClickListener { batteryMenu(it) }
        b.addView(battery, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, style.dp(20)))
        clock = style.text("", 12.5f, style.text, bold = true)
        clock.setPadding(style.dp(8), 0, style.dp(6), 0)
        style.hoverable(clock, 6f)
        clock.setOnClickListener { cards.toggleCenter() }
        b.addView(clock, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, style.dp(20)))
        return b
    }

    private fun updateStatus() {
        if (!::battery.isInitialized) return
        battery.visibility = if (batteryLevel < 0) View.GONE else View.VISIBLE
        battery.text = if (charging) "$batteryLevel% ⚡" else "$batteryLevel%"
        batteryGlyph.level = batteryLevel / 100f
        battery.invalidate()
    }

    fun languageChanged() {
        if (!::language.isInitialized) return
        val now = host.language()
        language.visibility = if (now == null) View.GONE else View.VISIBLE
        language.text = now
    }

    private lateinit var cards: NoteCards
    private lateinit var trayBox: LinearLayout

    val quiet get() = full != null

    fun showTray() {
        if (!::trayBox.isInitialized) return
        trayBox.removeAllViews()
        val services = host.runtime.services
        val tray = services.tray ?: return
        for (item in services.trayItems) {
            val picture = item.pixmap?.let(services::bitmap) ?: item.iconName?.let { services.icon(it, item.iconDir) }
            val v = ImageView(ui)
            if (picture != null) v.setImageBitmap(picture) else v.setImageDrawable(Glyph(Glyph.Kind.WINDOWS, style.text))
            v.setPadding(style.dp(5), style.dp(2), style.dp(5), style.dp(2))
            v.contentDescription = item.title
            style.hoverable(v, 6f)
            val menu = Runnable { trayMenu(item, v) }
            v.tag = menu
            v.setOnClickListener {
                if (item.menuOnly && item.menu != null) menu.run() else tray.activate(item, cx.toInt(), cy.toInt())
            }
            v.setOnHoverListener { view, e ->
                if (e.actionMasked == MotionEvent.ACTION_HOVER_ENTER && item.title.isNotEmpty()) showTip(item.title, view, DeskPrefs.SIDE_BOTTOM)
                if (e.actionMasked == MotionEvent.ACTION_HOVER_EXIT) hideTip()
                false
            }
            trayBox.addView(v, LinearLayout.LayoutParams(style.dp(28), style.dp(22)))
        }
    }

    private fun trayMenu(
        item: dev.omalauncher.dbus.TrayItem,
        v: View,
    ) {
        val tray = host.runtime.services.tray ?: return
        tray.menu(item) { entries ->
            root.post {
                if (entries.isEmpty()) return@post tray.activate(item, cx.toInt(), cy.toInt(), second = true)
                var line = false
                val items =
                    entries.mapNotNull { e ->
                        if (e.separator) {
                            line = true
                            return@mapNotNull null
                        }
                        MenuItem(e.label, checked = e.checked, enabled = e.enabled && e.children.isEmpty(), separatorBefore = line) { tray.choose(item, e) }.also { line = false }
                    }
                showMenu(items, anchorOf(v))
            }
        }
    }

    fun volumeChanged() {
        val now = host.sound.volume
        soundGlyph.level = now.toFloat() / host.sound.loudest
        volumeSlider?.show(now)
    }

    fun titlesChanged() {
        appName.text = top()?.title?.text ?: ""
        appName.visibility = if (appName.text.isEmpty()) View.GONE else View.VISIBLE
    }

    fun top(): DeskWindow? = windows.lastOrNull { !it.minimized }

    private fun screenResized(
        oldWidth: Int,
        oldHeight: Int,
    ) {
        host.runtime.monitor = ui.resources.displayMetrics
        closeMenus()
        val from = workArea(oldWidth, oldHeight)
        rebuildChrome()
        val to = workArea()
        windows.forEach { it.screenResized(from, to) }
        moveTo(cx * root.width / oldWidth, cy * root.height / oldHeight)
        loadWallpaper()
    }

    private var keepResolution: KeepResolution? = null

    fun askKeepResolution(seconds: Int) {
        val ask =
            keepResolution ?: KeepResolution(this).also {
                closeMenus()
                keepResolution = it
                root.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            }
        ask.countdown(seconds)
    }

    fun resolutionAnswered() {
        keepResolution?.let(root::removeView)
        keepResolution = null
        windows.forEach { (it.content as? SettingsContent)?.build() }
    }

    fun workArea(
        w: Int = root.width,
        h: Int = root.height,
    ): Rect {
        val reserve = if (prefs.dockAutoHide) 0 else dock.extent()
        return when (prefs.dockSide) {
            DeskPrefs.SIDE_LEFT -> Rect(reserve, barHeight, w, h)
            DeskPrefs.SIDE_BOTTOM -> Rect(0, barHeight, w, h - reserve)
            else -> Rect(0, barHeight, w - reserve, h)
        }
    }

    fun linuxSize(
        width: Int,
        height: Int,
    ): Pair<Int, Int> {
        val scale = host.runtime.wm.scale
        return (width * scale).roundToInt() to (height * scale).roundToInt() + DeskWindow.barHeight(style)
    }

    fun addWindow(
        content: DeskContent,
        width: Int = 0,
        height: Int = 0,
    ): DeskWindow {
        if (full != null) full?.toggleFullscreen()
        val w = DeskWindow(this, content)
        val work = workArea()
        val ww = if (width > 0) width else if (content.portrait) (work.height() * 0.48f).toInt() else (work.width() * 0.6f).toInt()
        val wh = if (height > 0) height else if (content.portrait) (work.height() * 0.9f).toInt() else (work.height() * 0.68f).toInt()
        val at = DeskLayout.cascade(windows.size, work, ww + 2 * w.border, wh + 2 * w.border, style.dp(32))
        layer.addView(w, FrameLayout.LayoutParams(at.width(), at.height()))
        w.x = at.left.toFloat()
        w.y = at.top.toFloat()
        w.alpha = 0f
        w.scaleX = 0.96f
        w.scaleY = 0.96f
        w.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(150).setInterpolator(DecelerateInterpolator()).start()
        windows += w
        focus(w)
        dock.rebuild()
        return w
    }

    private fun park(): ParkedWindows {
        val parked = ParkedWindows(workArea(), windows.mapNotNull { it.park() })
        windows.clear()
        return parked
    }

    private fun unpark() {
        val before = host.parked ?: return
        host.parked = null
        for (p in before.windows) p.again(this)?.let { addWindow(it).settle(p, before.area, workArea()) }
    }

    fun removeWindow(w: DeskWindow) {
        if (full === w) exitFullscreen(w)
        layer.removeView(w)
        windows -= w
        top()?.let { focus(it) } ?: titlesChanged()
        host.activity?.shareFocus()
        dock.rebuild()
    }

    fun takeKeyboard() = keys.attach()

    val typing get() = launchpad != null || keepResolution != null || shotPicker != null

    fun typing(on: Boolean) {
        keys.active = on
        if (on) top()?.focused(true)
    }

    fun focus(w: DeskWindow) {
        closeMenus()
        if (full != null && full !== w) full?.toggleFullscreen()
        if (w.minimized) {
            w.restoreFromDock()
            dock.rebuild()
        }
        val previous = top()
        if (windows.lastOrNull() !== w) {
            windows -= w
            windows += w
            w.raise()
        }
        if (previous !== w) previous?.focused(false)
        w.focused(true)
        titlesChanged()
        host.activity?.shareFocus()
    }

    private fun focusNone() {
        top()?.focused(false)
        closeMenus()
    }

    fun windowMinimized(w: DeskWindow) {
        w.focused(false)
        windows -= w
        windows.add(0, w)
        top()?.focused(true)
        titlesChanged()
        host.activity?.shareFocus()
        dock.rebuild()
    }

    fun activateKey(key: String) {
        val w = windows.lastOrNull { it.content.appKey == key } ?: return
        focus(w)
    }

    fun activate(app: DeskApp) {
        val existing = windows.lastOrNull { it.content.appKey == app.key }
        if (existing != null) focus(existing) else launch(app)
    }

    fun launch(app: DeskApp) {
        when (app.kind) {
            DeskApp.Kind.BUILT_IN ->
                when (app.key) {
                    DeskApps.FILES -> addWindow(FilesContent(this, app.icon))
                    DeskApps.SETTINGS -> windows.firstOrNull { it.content is SettingsContent }?.let { focus(it) } ?: addWindow(SettingsContent(this, app.icon), style.dp(760), style.dp(560))
                    DeskApps.TERMINAL -> host.runtime.terminal(null, "Terminal")
                }
            DeskApp.Kind.LINUX ->
                if (app.linux?.exec == dev.omalauncher.linux.FILES_COMMAND) {
                    apps.find(DeskApps.FILES)?.let(::launch)
                } else {
                    app.linux?.let { host.runtime.launch(it) }
                }
            DeskApp.Kind.ANDROID -> {
                if (!host.shell.up) {
                    showNotice(ui.getString(R.string.desk_need_shell))
                    return
                }
                val component = app.component ?: return
                val scale = prefs.scaleOf(app.pkg)
                addWindow(AndroidContent(ui, host.shell, app.key, listOf("-n", component.flattenToString()), app.icon, app.label, app.portrait, ui.resources.displayMetrics.densityDpi, scale)).scalePercent = scale
            }
        }
    }

    fun openIntent(
        intent: Intent,
        args: List<String>,
        label: String,
    ) {
        val resolved = ui.packageManager.resolveActivity(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
        val handler = resolved?.takeIf { it.packageName != "android" && it.name != "com.android.internal.app.ResolverActivity" }
        val target = handler?.let { listOf("-n", it.packageName + "/" + it.name) }.orEmpty()
        val icon = handler?.let { apps.androidIcon(it.packageName) } ?: Glyph(Glyph.Kind.FILE, style.text)
        openAndroid(handler?.let { "a:" + it.packageName } ?: "f:$label", listOf("-a", Intent.ACTION_VIEW) + args + target, label, icon)
    }

    fun openAndroid(
        key: String,
        args: List<String>,
        label: String,
        icon: android.graphics.drawable.Drawable?,
    ) {
        if (!host.shell.up) return showNotice(ui.getString(R.string.desk_need_shell))
        addWindow(AndroidContent(ui, host.shell, key, args, icon, label, false, ui.resources.displayMetrics.densityDpi, prefs.windowScale))
    }

    fun openFiles(guest: String?) {
        val files = FilesContent(this, apps.find(DeskApps.FILES)?.icon)
        if (guest != null) files.show(guest)
        addWindow(files)
    }

    private fun openAssistant() {
        val label = ui.getString(R.string.desk_assistant)
        host.pending = android.content.Intent(ui, host.runtime.voiceActivity).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        openAndroid("assistant", listOf("-n", "${ui.packageName}/${dev.omalauncher.DeskIntentActivity::class.java.name}"), label, ui.applicationInfo.loadIcon(ui.packageManager))
    }

    fun showNotice(text: String) {
        notice.text = text
        notice.visibility = View.VISIBLE
        notice.alpha = 0f
        notice.animate().alpha(1f).setDuration(150).start()
        notice.removeCallbacks(hideNotice)
        notice.postDelayed(hideNotice, 4500)
    }

    private val hideNotice = Runnable { notice.animate().alpha(0f).setDuration(250).withEndAction { notice.visibility = View.GONE }.start() }

    fun showTip(
        label: String,
        anchor: View,
        side: String,
    ) {
        tip.text = label
        tip.visibility = View.VISIBLE
        tip.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val at = IntArray(2)
        anchor.getLocationInWindow(at)
        val gap = style.dp(10)
        when (side) {
            DeskPrefs.SIDE_RIGHT -> {
                tip.x = (at[0] - tip.measuredWidth - gap).toFloat()
                tip.y = (at[1] + (anchor.height - tip.measuredHeight) / 2).toFloat()
            }
            DeskPrefs.SIDE_LEFT -> {
                tip.x = (at[0] + anchor.width + gap).toFloat()
                tip.y = (at[1] + (anchor.height - tip.measuredHeight) / 2).toFloat()
            }
            else -> {
                tip.x = (at[0] + (anchor.width - tip.measuredWidth) / 2).toFloat()
                tip.y = (at[1] - tip.measuredHeight - gap).toFloat()
            }
        }
    }

    fun hideTip() {
        tip.visibility = View.GONE
    }

    fun snapPreview(r: Rect?) {
        if (r == null) {
            snap.visibility = View.GONE
            return
        }
        val lp = snap.layoutParams as FrameLayout.LayoutParams
        if (lp.width != r.width() || lp.height != r.height()) {
            lp.width = r.width()
            lp.height = r.height()
            snap.layoutParams = lp
        }
        snap.x = r.left.toFloat()
        snap.y = r.top.toFloat()
        snap.visibility = View.VISIBLE
    }

    fun enterFullscreen(w: DeskWindow) {
        full = w
        for (o in windows) if (o !== w) o.visibility = View.INVISIBLE
        fullLights.visibility = View.VISIBLE
        showBar(false)
        if (dock.shown) dock.reveal(false)
        pointerActive()
    }

    fun exitFullscreen(w: DeskWindow) {
        if (full !== w) return
        full = null
        for (o in windows) if (!o.minimized) o.visibility = View.VISIBLE
        top()?.raise()
        fullLights.visibility = View.GONE
        showBar(true)
        if (!prefs.dockAutoHide) dock.reveal(true)
        pointerActive()
    }

    private fun showBar(show: Boolean) {
        barShown = show
        bar.animate().translationY(if (show) 0f else -barHeight - style.dp(2f).toFloat()).setDuration(if (show) 150 else 220).setInterpolator(DecelerateInterpolator()).start()
    }

    private val hidePointer = Runnable { if (full != null) pointer.animate().alpha(0f).setDuration(300).start() }

    private fun pointerActive() {
        pointer.animate().cancel()
        pointer.alpha = 1f
        root.removeCallbacks(hidePointer)
        if (full != null) root.postDelayed(hidePointer, 2500)
    }

    private fun edges() {
        val w = root.width
        val h = root.height
        if (w == 0) return
        if (full == null && !prefs.dockAutoHide) {
            if (!dock.shown) dock.reveal(true)
        } else if (!dock.shown && dock.near(cx, cy, w, h)) {
            dock.reveal(true)
        } else if (dock.shown && dock.away(cx, cy, w, h) && menu?.showing != true && SystemClock.uptimeMillis() >= dockHeldUntil) {
            dock.reveal(false)
        }
        if (full != null) {
            if (!barShown && cy <= style.dp(3)) showBar(true) else if (barShown && cy > barHeight + style.dp(48) && menu?.showing != true) showBar(false)
        }
        if (buttons == 0) {
            val edge = windows.asReversed().firstOrNull { !it.minimized && it.visibility == View.VISIBLE && it.bounds().contains(cx.toInt(), cy.toInt()) }?.edgeAt(cx, cy) ?: 0
            pointer.shape =
                when (edge) {
                    DeskWindow.LEFT, DeskWindow.RIGHT -> PointerView.Shape.HORIZONTAL
                    DeskWindow.TOP, DeskWindow.BOTTOM -> PointerView.Shape.VERTICAL
                    DeskWindow.LEFT or DeskWindow.TOP, DeskWindow.RIGHT or DeskWindow.BOTTOM -> PointerView.Shape.DIAGONAL
                    DeskWindow.RIGHT or DeskWindow.TOP, DeskWindow.LEFT or DeskWindow.BOTTOM -> PointerView.Shape.ANTI_DIAGONAL
                    else -> PointerView.Shape.ARROW
                }
            pointer.look(if (edge == 0 && linuxAt(cx, cy) != null) linuxCursor else shapes[pointer.shape] ?: CursorLook.ARROW)
        }
    }

    private val shapes =
        mapOf(
            PointerView.Shape.HORIZONTAL to CursorLook(CursorShape.EW_RESIZE),
            PointerView.Shape.VERTICAL to CursorLook(CursorShape.NS_RESIZE),
            PointerView.Shape.DIAGONAL to CursorLook(CursorShape.NWSE_RESIZE),
            PointerView.Shape.ANTI_DIAGONAL to CursorLook(CursorShape.NESW_RESIZE),
        )

    private var linuxCursor = CursorLook.ARROW

    private fun windowAt(
        x: Float,
        y: Float,
    ) = windows.asReversed().firstOrNull { !it.minimized && it.visibility == View.VISIBLE && it.bounds().contains(x.toInt(), y.toInt()) }

    fun linuxAt(
        x: Float,
        y: Float,
    ): LinuxContent? {
        if (launchpad != null || overview != null || menu?.showing == true) return null
        return windowAt(x, y)?.takeIf { it.contentRect().contains(x.toInt(), y.toInt()) }?.content as? LinuxContent
    }

    fun cursorChanged(look: CursorLook) {
        linuxCursor = look
        windows.forEach { (it.content as? LinuxContent)?.cursor(look) }
        edges()
    }

    fun carry(picture: Bitmap?) {
        pointer.carried = picture
    }

    private fun realMouse(e: MotionEvent) {
        if (pointer.visibility == View.VISIBLE) pointer.visibility = View.INVISIBLE
        cx = e.x
        cy = e.y
        edges()
    }

    private fun mouseEvent(
        action: Int,
        buttonState: Int,
        vScroll: Float = 0f,
        hScroll: Float = 0f,
    ): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            x = cx
            y = cy
            pressure = if (buttonState != 0) 1f else 0f
            setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll)
            setAxisValue(MotionEvent.AXIS_HSCROLL, hScroll)
        })
        val now = SystemClock.uptimeMillis()
        return MotionEvent.obtain(if (buttonState != 0 || action == MotionEvent.ACTION_UP) downTime else now, now, action, 1, props, coords, keyboard.metaState, buttonState, 1f, 1f, DESK_DEVICE, 0, InputDevice.SOURCE_MOUSE, 0)
    }

    fun move(
        dxDp: Float,
        dyDp: Float,
    ) {
        if (pointer.visibility != View.VISIBLE) pointer.visibility = View.VISIBLE
        val d = style.density
        if (host.runtime.wm.mouseLocked) {
            val scale = host.runtime.wm.scale
            host.runtime.wm.relativeMove(dxDp * d / scale, dyDp * d / scale)
            return
        }
        cx = (cx + dxDp * d).coerceIn(0f, root.width - 1f)
        cy = (cy + dyDp * d).coerceIn(0f, root.height - 1f)
        pointer.moveTo(cx, cy)
        pointerActive()
        if (buttons != 0) {
            mouseEvent(MotionEvent.ACTION_MOVE, buttons).also {
                root.dispatchTouchEvent(it)
                it.recycle()
            }
        } else {
            mouseEvent(MotionEvent.ACTION_HOVER_MOVE, 0).also {
                root.dispatchGenericMotionEvent(it)
                it.recycle()
            }
        }
        edges()
    }

    fun moveTo(
        x: Float,
        y: Float,
    ) = move((x - cx) / style.density, (y - cy) / style.density)

    fun button(
        button: Int,
        down: Boolean,
    ) {
        pointerActive()
        if (down) {
            if (buttons != 0) return
            if (button == Touchpad.BUTTON_SECONDARY && contextMenuAt(cx, cy)) {
                swallowed = button
                return
            }
            if (menu?.showing == true && !insideMenu(cx, cy)) {
                pressedOutsideMenu = floatArrayOf(cx, cy)
                swallowed = button
                return
            }
            downTime = SystemClock.uptimeMillis()
            buttons = button
            mouseEvent(MotionEvent.ACTION_DOWN, buttons).also {
                root.dispatchTouchEvent(it)
                it.recycle()
            }
        } else {
            if (swallowed == button) {
                swallowed = 0
                pressedOutsideMenu?.let { if (Math.hypot((cx - it[0]).toDouble(), (cy - it[1]).toDouble()) < style.dp(6)) closeMenus() }
                pressedOutsideMenu = null
                return
            }
            if (buttons == 0) return
            mouseEvent(MotionEvent.ACTION_UP, 0).also {
                root.dispatchTouchEvent(it)
                it.recycle()
            }
            buttons = 0
            edges()
        }
    }

    fun click(button: Int = Touchpad.BUTTON_PRIMARY) {
        button(button, true)
        button(button, false)
    }

    fun scroll(
        h: Float,
        v: Float,
    ) {
        mouseEvent(MotionEvent.ACTION_SCROLL, 0, v, h).also {
            root.dispatchGenericMotionEvent(it)
            it.recycle()
        }
    }

    private fun insideMenu(
        x: Float,
        y: Float,
    ): Boolean {
        val m = menu ?: return false
        if (!m.showing || m.childCount == 0) return false
        val list = m.getChildAt(0)
        return x >= list.x && y >= list.y && x < list.x + list.width && y < list.y + list.height
    }

    private fun contextMenuAt(
        x: Float,
        y: Float,
    ): Boolean {
        if (launchpad != null || overview != null || switcher != null) return false
        if (dock.shown && hit(dock, x, y)) {
            val item = (0 until dock.childCount).map { dock.getChildAt(it) }.firstOrNull { hit(it, x, y) }
            (item?.tag as? Runnable)?.run()
            return true
        }
        if (hit(bar, x, y)) {
            if (::trayBox.isInitialized) (0 until trayBox.childCount).map { trayBox.getChildAt(it) }.firstOrNull { hit(it, x, y) }?.let { (it.tag as? Runnable)?.run() }
            return true
        }
        val window = windows.asReversed().firstOrNull { !it.minimized && it.visibility == View.VISIBLE && it.bounds().contains(x.toInt(), y.toInt()) }
        if (window == null) {
            desktopMenu(Rect(x.toInt(), y.toInt(), x.toInt(), y.toInt()))
            return true
        }
        if (!window.contentRect().contains(x.toInt(), y.toInt())) {
            appMenuFor(window, Rect(x.toInt(), y.toInt(), x.toInt(), y.toInt()))
            return true
        }
        return false
    }

    private fun hit(
        v: View,
        x: Float,
        y: Float,
    ): Boolean {
        if (v.visibility != View.VISIBLE) return false
        val at = IntArray(2)
        v.getLocationInWindow(at)
        return x >= at[0] && y >= at[1] && x < at[0] + v.width && y < at[1] + v.height
    }

    fun showMenu(
        items: List<MenuItem>,
        anchor: Rect,
        below: Boolean = true,
        dismissed: () -> Unit = {},
    ) {
        closeMenus()
        val m =
            DeskMenu(style, root) {
                if (menu?.showing != true) menu = null
                dismissed()
            }
        menu = m
        m.show(items, anchor, below)
        pointer.bringToFront()
    }

    fun closeMenus() {
        volumeSlider = null
        menu?.dismiss()
        menu = null
    }

    fun anchorOf(v: View): Rect {
        val at = IntArray(2)
        v.getLocationInWindow(at)
        return Rect(at[0], at[1], at[0] + v.width, at[1] + v.height)
    }

    private fun deskMenu(v: View) =
        showMenu(
            listOf(
                MenuItem(ui.getString(R.string.desk_overview)) { openOverview() },
                MenuItem(ui.getString(R.string.desk_show_desktop)) { showDesktop() },
                MenuItem(ui.getString(R.string.desk_shot)) { openShotPicker() },
                MenuItem(ui.getString(R.string.desk_settings), separatorBefore = true) { apps.find(DeskApps.SETTINGS)?.let(::activate) },
                MenuItem(ui.getString(R.string.desk_exit), separatorBefore = true) { host.exitDesk() },
            ),
            anchorOf(v),
        )

    private fun appMenu(v: View) {
        val w = top() ?: return
        appMenuFor(w, anchorOf(v))
    }

    fun linuxMenu(
        w: DeskWindow,
        x: Int,
        y: Int,
    ) {
        val at = w.contentRect()
        appMenuFor(w, Rect(at.left + x, at.top + y, at.left + x, at.top + y))
    }

    private fun appMenuFor(
        w: DeskWindow,
        anchor: Rect,
    ) = showMenu(
        if (w.fullscreen) {
            listOf(
                MenuItem(ui.getString(R.string.desk_exit_fullscreen)) { w.toggleFullscreen() },
                MenuItem(ui.getString(R.string.desk_minimize)) { w.minimize() },
                MenuItem(ui.getString(R.string.desk_close_window), separatorBefore = true) { w.close() },
            )
        } else {
            listOf(
                MenuItem(ui.getString(R.string.desk_minimize)) { w.minimize() },
                MenuItem(ui.getString(if (w.restore != null) R.string.desk_restore else R.string.desk_maximize)) { w.toggleMaximize() },
                MenuItem(ui.getString(R.string.desk_fullscreen)) { w.toggleFullscreen() },
                MenuItem(ui.getString(R.string.desk_snap_left), separatorBefore = true) { w.snapTo(Rect(workArea().left, workArea().top, workArea().centerX(), workArea().bottom)) },
                MenuItem(ui.getString(R.string.desk_snap_right)) { w.snapTo(Rect(workArea().centerX(), workArea().top, workArea().right, workArea().bottom)) },
                MenuItem(ui.getString(R.string.desk_close_window), separatorBefore = true) { w.close() },
            )
        },
        anchor,
    )

    fun windowMenu(
        w: DeskWindow,
        v: View,
    ) {
        val items =
            SCALES.map { percent ->
                MenuItem(ui.getString(R.string.desk_scale, percent), checked = w.scalePercent == percent) {
                    w.scalePercent = percent
                    w.content.setScale(percent)
                    prefs.setScaleOf(w.content.appKey.removePrefix("a:"), percent)
                }
            }
        showMenu(items, anchorOf(v))
    }

    private fun desktopMenu(anchor: Rect) =
        showMenu(
            listOf(
                MenuItem(ui.getString(R.string.desk_apps)) { toggleLaunchpad() },
                MenuItem(ui.getString(R.string.desk_overview)) { openOverview() },
                MenuItem(ui.getString(R.string.desk_assistant)) { openAssistant() },
                MenuItem(ui.getString(R.string.desk_settings), separatorBefore = true) { apps.find(DeskApps.SETTINGS)?.let(::activate) },
            ),
            anchor,
        )

    fun networkChanged() {
        if (!::networkView.isInitialized) return
        val now = host.network.now
        val kind =
            when (now.kind) {
                DeskNetwork.Kind.MOBILE -> Glyph.Kind.MOBILE
                DeskNetwork.Kind.WIRED -> Glyph.Kind.WIRED
                else -> Glyph.Kind.WIFI
            }
        networkView.setImageDrawable(Glyph(kind, style.text).apply { level = if (now.kind == DeskNetwork.Kind.NONE) 0f else now.level })
        networkView.contentDescription = networkTitle(now)
    }

    private fun networkTitle(now: DeskNetwork.Now) =
        when (now.kind) {
            DeskNetwork.Kind.NONE -> ui.getString(R.string.desk_network_none)
            DeskNetwork.Kind.WIFI -> now.name.ifEmpty { ui.getString(R.string.desk_network_wifi) }
            DeskNetwork.Kind.MOBILE -> now.name.ifEmpty { ui.getString(R.string.desk_network_mobile) }
            DeskNetwork.Kind.WIRED -> ui.getString(R.string.desk_network_wired)
        }

    private fun networkMenu(v: View) {
        val now = host.network.now
        val settings = if (now.kind == DeskNetwork.Kind.MOBILE) android.provider.Settings.ACTION_NETWORK_OPERATOR_SETTINGS else android.provider.Settings.ACTION_WIFI_SETTINGS
        showMenu(
            listOf(
                MenuItem(networkTitle(now), checked = now.kind != DeskNetwork.Kind.NONE, enabled = false),
                MenuItem(ui.getString(R.string.desk_network_settings), separatorBefore = true) {
                    openAndroid("a:com.android.settings", listOf("-a", settings), ui.getString(R.string.desk_network_settings_title), apps.androidIcon("com.android.settings"))
                },
            ),
            anchorOf(v),
        )
    }

    fun privacyChanged() {
        if (!::privacyView.isInitialized) return
        val privacy = host.privacy
        val dots = android.text.SpannableStringBuilder()
        fun dot(color: Int) {
            if (dots.isNotEmpty()) dots.append(' ')
            dots.append("●", android.text.style.ForegroundColorSpan(color), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (privacy.camera) dot(CAMERA_DOT)
        if (privacy.microphone) dot(MICROPHONE_DOT)
        privacyView.text = dots
        privacyView.visibility = if (dots.isEmpty()) View.GONE else View.VISIBLE
        privacyView.contentDescription = privacyLines().joinToString(", ")
    }

    private fun privacyLines() =
        listOfNotNull(
            ui.getString(R.string.desk_privacy_camera).takeIf { host.privacy.camera },
            ui.getString(R.string.desk_privacy_microphone).takeIf { host.privacy.microphone },
        )

    private fun privacyMenu(v: View) {
        showMenu(privacyLines().map { MenuItem(it, enabled = false) }, anchorOf(v))
    }

    fun bluetoothChanged() {
        if (!::bluetoothView.isInitialized) return
        val now = host.bluetooth.now()
        bluetoothView.visibility = if (now.present) View.VISIBLE else View.GONE
        bluetoothView.setImageDrawable(Glyph(Glyph.Kind.BLUETOOTH, style.text).apply { level = if (now.on) 1f else 0f })
        bluetoothView.contentDescription = ui.getString(R.string.desk_bluetooth)
    }

    private fun bluetoothMenu(v: View) {
        val now = host.bluetooth.now()
        val lines = mutableListOf(MenuItem(ui.getString(if (now.on) R.string.desk_bluetooth_on else R.string.desk_bluetooth_off), enabled = false))
        for (name in now.devices) lines += MenuItem(name, checked = true, enabled = false)
        lines += MenuItem(ui.getString(R.string.desk_bluetooth_settings), separatorBefore = true) {
            openAndroid("a:com.android.settings", listOf("-a", android.provider.Settings.ACTION_BLUETOOTH_SETTINGS), ui.getString(R.string.desk_bluetooth), apps.androidIcon("com.android.settings"))
        }
        showMenu(lines, anchorOf(v))
    }

    fun askShare(
        app: String,
        answer: (Boolean) -> Unit,
    ) {
        var done = false
        fun once(yes: Boolean) {
            if (done) return
            done = true
            answer(yes)
        }
        val who = app.ifEmpty { ui.getString(R.string.desk_share_someone) }
        val at = Rect(root.width / 2 - style.dp(120), barHeight, root.width / 2 + style.dp(120), barHeight)
        showMenu(
            listOf(
                MenuItem(ui.getString(R.string.desk_share_ask, who), enabled = false),
                MenuItem(ui.getString(R.string.desk_share_allow), separatorBefore = true) { once(true) },
                MenuItem(ui.getString(R.string.desk_share_deny)) { once(false) },
            ),
            at,
        ) { root.post { once(false) } }
    }

    fun sharingChanged(on: Boolean) {
        if (!::shareView.isInitialized) return
        shareView.visibility = if (on) View.VISIBLE else View.GONE
    }

    private fun batteryMenu(v: View) {
        val meter = ui.getSystemService(BatteryManager::class.java)
        val amps = meter.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW).takeIf { it != Long.MIN_VALUE && it != 0L }?.let { kotlin.math.abs(it) / 1_000_000f }
        val left = meter.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER).takeIf { it > 0 }?.let { it / 1_000_000f }
        val lines = mutableListOf(MenuItem(ui.getString(if (charging) R.string.desk_battery_charging else R.string.desk_battery_on_battery, batteryLevel), enabled = false))
        val full = if (charging) meter.computeChargeTimeRemaining().takeIf { it > 0 } else null
        val lasts = if (!charging && amps != null && left != null) (left / amps * 3_600_000).toLong() else null
        full?.let { lines += MenuItem(ui.getString(R.string.desk_battery_full_in, duration(it)), enabled = false) }
        lasts?.let { lines += MenuItem(ui.getString(R.string.desk_battery_lasts, duration(it)), enabled = false) }
        if (amps != null && batteryVolts > 0) lines += MenuItem(ui.getString(R.string.desk_battery_draw, String.format(ui.resources.configuration.locales[0], "%.1f", amps * batteryVolts)), enabled = false)
        lines += MenuItem(ui.getString(R.string.desk_battery_settings), separatorBefore = true) {
            openAndroid("a:com.android.settings", listOf("-a", Intent.ACTION_POWER_USAGE_SUMMARY), ui.getString(R.string.desk_battery_title), apps.androidIcon("com.android.settings"))
        }
        showMenu(lines, anchorOf(v))
    }

    private fun duration(ms: Long): String {
        val minutes = ms / 60_000
        val format = android.icu.text.MeasureFormat.getInstance(ui.resources.configuration.locales[0], android.icu.text.MeasureFormat.FormatWidth.SHORT)
        val hours = android.icu.util.Measure(minutes / 60, android.icu.util.MeasureUnit.HOUR)
        val rest = android.icu.util.Measure(minutes % 60, android.icu.util.MeasureUnit.MINUTE)
        return if (minutes >= 60) format.formatMeasures(hours, rest) else format.formatMeasures(rest)
    }

    private fun soundMenu(v: View) {
        thread(name = "desk-sound") {
            val playing = host.sound.playing()
            val outputs = host.sound.outputs().filter { it.id != 0 }
            root.post {
                val volume = DeskSlider(style, 0..host.sound.loudest, 1, host.sound.volume, { host.sound.volume = it }, { })
                volumeSlider = volume
                showMenu(
                    listOf(
                        MenuItem(ui.getString(R.string.desk_settings_sound), enabled = false),
                        MenuItem("", own = volume),
                        MenuItem(ui.getString(R.string.desk_settings_output), enabled = false, separatorBefore = true),
                    ) +
                        outputs.map { o ->
                            MenuItem(o.name, checked = o.id == playing, enabled = host.shell.up) { thread(name = "desk-sound") { host.shell.audio(o.id) } }
                        },
                    anchorOf(v),
                )
            }
        }
    }

    private fun refreshApps(shown: () -> Unit) {
        host.scope.launch {
            val before = apps.all().map { it.key }
            host.runtime.refreshApps()
            apps.refresh()
            if (apps.all().map { it.key } != before) shown()
        }
    }

    fun toggleLaunchpad() {
        if (launchpad != null) return closeLaunchpad()
        closeMenus()
        val l = Launchpad(this)
        launchpad = l
        host.activity?.shareFocus()
        root.addView(l, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        l.alpha = 0f
        l.animate().alpha(1f).setDuration(140).start()
        l.post { l.open() }
        refreshApps { l.reload() }
        if (dock.shown && prefs.dockAutoHide) dock.reveal(false)
    }

    fun closeLaunchpad() {
        val l = launchpad ?: return
        launchpad = null
        host.activity?.shareFocus()
        l.animate().alpha(0f).setDuration(120).withEndAction { root.removeView(l) }.start()
    }

    private fun mru() = windows.asReversed().toList()

    fun openSwitcher() {
        if (switcher != null || windows.isEmpty()) return
        closeMenus()
        switcher =
            showWindows(SWITCHER_TALLEST, mru(), if (windows.size > 1) 1 else 0) { w ->
                closeSwitcher(commit = false)
                w?.let(::focus)
            }
    }

    private fun showWindows(
        tallest: Float,
        order: List<DeskWindow>,
        selected: Int,
        picked: (DeskWindow?) -> Unit,
    ): WindowPanel {
        val panel = WindowPanel(this, tallest, picked)
        root.addView(panel, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        panel.open(order, selected)
        val live = order.filter { !it.minimized }
        var left = live.size
        live.forEach { w -> w.grabSnapshot { if (--left == 0 && panel.parent != null) panel.refresh() } }
        return panel
    }

    fun stepSwitcher(delta: Int) = switcher?.step(delta)

    fun closeSwitcher(commit: Boolean) {
        val s = switcher ?: return
        switcher = null
        root.removeView(s)
        if (commit) s.chosen()?.let { focus(it) }
    }

    fun openOverview() {
        if (overview != null) return closeOverview()
        closeMenus()
        overview =
            showWindows(OVERVIEW_TALLEST, mru(), -1) { w ->
                closeOverview()
                w?.let(::focus)
            }
    }

    fun closeOverview() {
        val o = overview ?: return
        overview = null
        root.removeView(o)
    }

    fun openShotPicker(mode: ShotPicker.Mode = ShotPicker.Mode.AREA) {
        if (!host.shell.up) return showNotice(ui.getString(R.string.desk_need_shell))
        closeMenus()
        closeShotPicker()
        shotPicker = ShotPicker(this, mode).also { root.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)) }
        host.activity?.shareFocus()
    }

    fun closeShotPicker() {
        val p = shotPicker ?: return
        shotPicker = null
        root.removeView(p)
        host.activity?.shareFocus()
    }

    fun shootScreen() {
        if (!host.shell.up) return showNotice(ui.getString(R.string.desk_need_shell))
        host.screenshots.take(this)
    }

    fun shootArea(area: Rect) = host.screenshots.take(this, area)

    fun shootWindow(w: DeskWindow) {
        focus(w)
        host.screenshots.take(this, w.visibleBounds(), style.dp(DeskWindow.RADIUS).toFloat())
    }

    fun afterClean(then: () -> Unit) {
        closeMenus()
        closeShotPicker()
        shotCard?.let(::closeShot)
        pointer.alpha = 0f
        tip.visibility = View.GONE
        var frames = CLEAN_FRAMES
        val clock = android.view.Choreographer.getInstance()
        clock.postFrameCallback(
            object : android.view.Choreographer.FrameCallback {
                override fun doFrame(at: Long) {
                    if (--frames > 0) clock.postFrameCallback(this) else then()
                }
            },
        )
    }

    fun cleaned() {
        pointer.alpha = 1f
    }

    fun showShot(shot: Shot) {
        if (!prefs.shotCard) return
        shotCard?.let(::closeShot)
        shotCard = ShotCard(this, shot).also { root.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, style.dp(20), style.dp(20)) }) }
    }

    fun closeShot(card: ShotCard) {
        if (shotCard === card) shotCard = null
        root.removeView(card)
    }

    fun showDesktop() {
        val visible = windows.filter { !it.minimized }
        if (visible.isNotEmpty()) {
            hiddenForDesktop = visible
            visible.forEach { it.minimize() }
        } else {
            hiddenForDesktop.filter { it in windows }.forEach { focus(it) }
            hiddenForDesktop = emptyList()
        }
    }

    fun back() {
        if (closeOverlays()) return
        top()?.content?.back()
    }

    private fun closeOverlays(): Boolean {
        when {
            menu?.showing == true -> closeMenus()
            shotPicker != null -> closeShotPicker()
            launchpad != null -> closeLaunchpad()
            switcher != null -> closeSwitcher(false)
            overview != null -> closeOverview()
            else -> return false
        }
        return true
    }

    fun softKey(event: KeyEvent): Boolean = if (keyboard.latched) keyboard.handle(event) else key(event)

    fun key(event: KeyEvent): Boolean = ownKey(event) || top()?.content?.key(event) ?: false

    fun ownKey(event: KeyEvent): Boolean {
        val down = event.action == KeyEvent.ACTION_DOWN
        val code = event.keyCode
        if (keepResolution != null) {
            if (down && code == KeyEvent.KEYCODE_ESCAPE) host.monitorMode.goBack()
            if (down && (code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER)) host.monitorMode.keep()
            return true
        }
        shotPicker?.let { p ->
            if (down && code == KeyEvent.KEYCODE_ESCAPE) closeShotPicker()
            if (down && code == KeyEvent.KEYCODE_SPACE) p.swap()
            return true
        }
        val grabbed = (top()?.content as? LinuxContent)?.toplevel?.wantsShortcuts ?: 0
        if (grabbed > 0 && launchpad == null && !(event.isMetaPressed && code == KeyEvent.KEYCODE_ESCAPE)) return false
        if (languageKey(event)) return true
        launchpad?.let { l ->
            if (!down) return true
            when (code) {
                KeyEvent.KEYCODE_ESCAPE -> closeLaunchpad()
                KeyEvent.KEYCODE_DEL -> l.backspace()
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> l.launchSelected()
                KeyEvent.KEYCODE_DPAD_LEFT -> l.moveSelection(-1)
                KeyEvent.KEYCODE_DPAD_RIGHT -> l.moveSelection(1)
                KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT -> closeLaunchpad()
                else -> event.unicodeChar.takeIf { it > 0 }?.let { l.type(it.toChar().toString()) }
            }
            return true
        }
        switcher?.let {
            when {
                code == KeyEvent.KEYCODE_TAB && down -> stepSwitcher(if (event.isShiftPressed) -1 else 1)
                code == KeyEvent.KEYCODE_ESCAPE && down -> closeSwitcher(false)
                (code == KeyEvent.KEYCODE_ENTER) && down -> closeSwitcher(true)
                (code == KeyEvent.KEYCODE_ALT_LEFT || code == KeyEvent.KEYCODE_ALT_RIGHT || code == KeyEvent.KEYCODE_CTRL_LEFT) && !down -> closeSwitcher(true)
            }
            return true
        }
        if (overview != null && down && code == KeyEvent.KEYCODE_ESCAPE) {
            closeOverview()
            return true
        }
        if (code == KeyEvent.KEYCODE_META_LEFT || code == KeyEvent.KEYCODE_META_RIGHT) {
            if (down && event.repeatCount == 0) metaAlone = true
            if (!down && metaAlone) {
                metaAlone = false
                toggleLaunchpad()
            }
            return true
        }
        if (down) metaAlone = false
        if (down && shortcut(event)) return true
        if (!down && (event.isMetaPressed || (event.isAltPressed && code == KeyEvent.KEYCODE_TAB))) return true
        return false
    }

    private fun languageKey(e: KeyEvent): Boolean {
        val pressed = e.isCtrlPressed && !e.isAltPressed && !e.isMetaPressed && e.keyCode == KeyEvent.KEYCODE_SPACE
        if (!pressed || e.device?.isVirtual != false || host.language() == null) return false
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) host.nextLanguage()
        return true
    }

    private fun shortcut(e: KeyEvent): Boolean {
        val w = top()
        val code = e.keyCode
        val switchKey = code == KeyEvent.KEYCODE_TAB && (e.isAltPressed || e.isMetaPressed || (e.isCtrlPressed && e.isAltPressed))
        when {
            switchKey -> {
                openSwitcher()
                if (e.isShiftPressed) stepSwitcher(-2)
            }
            e.isMetaPressed && code == KeyEvent.KEYCODE_SPACE -> toggleLaunchpad()
            code == KeyEvent.KEYCODE_SYSRQ || e.isMetaPressed && e.isShiftPressed && code == KeyEvent.KEYCODE_3 -> shootScreen()
            e.isMetaPressed && e.isShiftPressed && code in SHOT_KEYS -> openShotPicker()
            e.isAltPressed && code == KeyEvent.KEYCODE_F4 -> w?.close()
            e.isMetaPressed && code == KeyEvent.KEYCODE_Q -> w?.close()
            e.isMetaPressed && code == KeyEvent.KEYCODE_M -> w?.minimize()
            e.isMetaPressed && code == KeyEvent.KEYCODE_D -> showDesktop()
            e.isMetaPressed && code == KeyEvent.KEYCODE_F -> w?.toggleFullscreen()
            code == KeyEvent.KEYCODE_F11 -> w?.toggleFullscreen()
            e.isMetaPressed && code == KeyEvent.KEYCODE_DPAD_UP -> w?.toggleMaximize()
            e.isMetaPressed && code == KeyEvent.KEYCODE_DPAD_DOWN -> w?.minimize()
            e.isMetaPressed && code == KeyEvent.KEYCODE_DPAD_LEFT -> w?.snapTo(Rect(workArea().left, workArea().top, workArea().centerX(), workArea().bottom))
            e.isMetaPressed && code == KeyEvent.KEYCODE_DPAD_RIGHT -> w?.snapTo(Rect(workArea().centerX(), workArea().top, workArea().right, workArea().bottom))
            e.isMetaPressed && code == KeyEvent.KEYCODE_E -> apps.find(DeskApps.FILES)?.let(::launch)
            code == KeyEvent.KEYCODE_ESCAPE && closeOverlays() -> Unit
            code == KeyEvent.KEYCODE_ESCAPE && full != null && e.isShiftPressed -> full?.toggleFullscreen()
            else -> return false
        }
        return true
    }

    fun text(value: CharSequence) {
        launchpad?.let {
            it.type(value)
            return
        }
        if (keyboard.latched) keyboard.type(value) else top()?.content?.text(value)
    }

    fun gesture(g: dev.omalauncher.desk.input.PadGesture) {
        when (g) {
            dev.omalauncher.desk.input.PadGesture.SWITCH_START -> openSwitcher()
            dev.omalauncher.desk.input.PadGesture.SWITCH_NEXT -> stepSwitcher(1)
            dev.omalauncher.desk.input.PadGesture.SWITCH_PREVIOUS -> stepSwitcher(-1)
            dev.omalauncher.desk.input.PadGesture.SWITCH_END -> closeSwitcher(true)
            dev.omalauncher.desk.input.PadGesture.OVERVIEW -> openOverview()
            dev.omalauncher.desk.input.PadGesture.DESKTOP -> showDesktop()
            dev.omalauncher.desk.input.PadGesture.DOUBLE_TAP -> Unit
            dev.omalauncher.desk.input.PadGesture.TAP3 -> click(Touchpad.BUTTON_TERTIARY)
        }
    }

    fun rebuildChrome() {
        dock.layoutParams = dock.layoutParamsFor()
        dock.rebuild()
        dock.post { if (prefs.dockAutoHide) dock.hideNow() else dock.showNow() }
    }

    fun resizeDock() {
        dock.rebuild()
        dock.showNow()
        dockHeldUntil = SystemClock.uptimeMillis() + DOCK_PREVIEW_MS
        root.postDelayed(::edges, DOCK_PREVIEW_MS + 50)
    }

    fun relanguage() {
        ui = deskContext(context, prefs.language)
        style.context = ui
        resizeDesk()
    }

    fun resizeDesk() {
        closeMenus()
        style.scale = prefs.uiScale / 100f
        buildChrome()
        rebuildChrome()
        pointer.build()
        windows.forEach { it.restyle() }
        barShown = true
        if (full != null) showBar(false)
        updateClock()
        updateStatus()
        titlesChanged()
    }

    fun rescaleWindows() {
        host.runtime.monitorZoom = prefs.windowScale / 100f
        for (w in windows) {
            val app = w.content.appKey.removePrefix("a:")
            if (!w.content.scalable || prefs.hasOwnScale(app)) continue
            w.scalePercent = prefs.windowScale
            w.content.setScale(prefs.windowScale)
        }
    }

    fun state(): String =
        buildString {
            append("desk ${root.width}x${root.height} cursor ${cx.toInt()},${cy.toInt()} shell ${host.shell.up} dock ${dock.shown} full ${full != null}")
            append(" launchpad ${launchpad != null} switcher ${switcher?.index ?: -1} overview ${overview != null} menu ${menu?.showing == true}")
            for ((i, w) in windows.withIndex()) {
                val b = w.visibleBounds()
                append("\n$i ${w.content.appKey} '${w.title.text}' ${b.left},${b.top} ${b.width()}x${b.height()} min ${w.minimized} full ${w.fullscreen}")
            }
        }

    companion object {
        private const val CLEAN_FRAMES = 4
        private const val CAMERA_DOT = 0xFF34C759.toInt()
        private const val MICROPHONE_DOT = 0xFFFF9F0A.toInt()
        private val SHOT_KEYS = setOf(KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_S)
        const val DESK_DEVICE = 0
        const val SWITCHER_TALLEST = 0.2f
        const val OVERVIEW_TALLEST = 0.34f
        const val DOCK_PREVIEW_MS = 1500L
        val SCALES = listOf(75, 90, 100, 110, 125, 150)
    }
}

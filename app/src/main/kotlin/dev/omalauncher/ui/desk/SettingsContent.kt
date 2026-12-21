package dev.omalauncher.ui.desk

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.omalauncher.R
import dev.omalauncher.linux.LinuxDefaults
import dev.omalauncher.ui.desk.chrome.DeskSlider
import dev.omalauncher.ui.desk.chrome.DeskStyle
import dev.omalauncher.ui.desk.chrome.Glyph
import dev.omalauncher.ui.desk.chrome.MenuItem
import dev.omalauncher.ui.desk.chrome.WrapLayout
import kotlinx.coroutines.launch
import kotlin.concurrent.thread
import kotlin.math.roundToInt

@SuppressLint("ViewConstructor")
class SettingsContent(
    private val screen: DeskScreen,
    override val icon: Drawable?,
) : DeskContent {
    private val style: DeskStyle = screen.style
    private val context = screen.ui
    private val prefs get() = screen.prefs
    private val host get() = screen.host
    private val scroll = ScrollView(context)
    private val column = LinearLayout(context)
    override val view: View get() = scroll
    override val appKey get() = DeskApps.SETTINGS
    override val title get() = context.getString(R.string.desk_settings)
    private val shellListener: () -> Unit = { scroll.post { build() } }

    init {
        scroll.setBackgroundColor(style.panelSolid)
        column.orientation = LinearLayout.VERTICAL
        scroll.addView(column)
        build()
    }

    override fun attached(window: DeskWindow) = host.shell.listen(shellListener)

    override fun closed() = host.shell.unlisten(shellListener)

    override fun park(): (DeskScreen) -> DeskContent? {
        closed()
        return { s -> SettingsContent(s, icon) }
    }

    private fun s(id: Int) = context.getString(id)

    fun build() {
        column.removeAllViews()
        column.setPadding(style.dp(28), style.dp(18), style.dp(28), style.dp(28))
        section(R.string.desk_settings_monitor)
        val modes = host.monitorMode.options(screen.display)
        row(R.string.desk_settings_resolution, if (host.shell.up) null else s(R.string.desk_need_shell_short)) {
            segmented(
                listOf("" to s(R.string.desk_settings_native)) + modes.map { it to it.replace('x', '×') },
                host.monitorMode.current,
                enabled = host.shell.up,
            ) { host.monitorMode.tryOut(it) }
        }
        row(R.string.desk_settings_ui_scale) {
            slider(DeskPrefs.DESK_SIZES, prefs.uiScale) {
                prefs.uiScale = it
                scroll.post { screen.resizeDesk() }
            }
        }
        row(R.string.desk_settings_window_scale, s(R.string.desk_settings_window_scale_note)) {
            slider(DeskPrefs.WINDOW_SIZES, prefs.windowScale) {
                prefs.windowScale = it
                screen.rescaleWindows()
            }
        }
        row(R.string.desk_settings_open_on_connect) { toggle(prefs.openOnConnect) { prefs.openOnConnect = it } }
        row(R.string.desk_settings_language, s(R.string.desk_settings_language_note)) {
            chooser(listOf("" to s(R.string.desk_language_phone)) + DESK_LANGUAGES.map { it to languageName(it) }, prefs.language) {
                prefs.language = it
                host.runtime.followLanguage()
                scroll.post { screen.relanguage() }
            }
        }

        section(R.string.desk_settings_dock)
        row(R.string.desk_settings_dock_side) {
            segmented(
                listOf(DeskPrefs.SIDE_LEFT to s(R.string.desk_side_left), DeskPrefs.SIDE_BOTTOM to s(R.string.desk_side_bottom), DeskPrefs.SIDE_RIGHT to s(R.string.desk_side_right)),
                prefs.dockSide,
            ) {
                prefs.dockSide = it
                screen.rebuildChrome()
                build()
            }
        }
        row(R.string.desk_settings_dock_size) {
            slider(DeskPrefs.DOCK_SIZES, prefs.dockSize, live = {
                prefs.dockSize = it
                screen.resizeDock()
            }) { }
        }
        row(R.string.desk_settings_dock_hide) {
            toggle(prefs.dockAutoHide) {
                prefs.dockAutoHide = it
                screen.rebuildChrome()
            }
        }
        if (host.runtime.linuxReady) {
            row(R.string.desk_settings_browser, s(R.string.desk_settings_browser_note)) {
                val box = LinearLayout(context).apply { minimumHeight = style.dp(30) }
                host.scope.launch {
                    val options = listOf(LinuxDefaults.ANDROID to s(R.string.desk_browser_android)) + host.defaults.browsers().map { it.entry to it.name }
                    val now = host.defaults.browser()
                    box.addView(
                        chooser(options, now) { entry ->
                            host.scope.launch {
                                host.defaults.chooseBrowser(entry)
                                build()
                            }
                        },
                    )
                }
                box
            }
        }

        section(R.string.desk_wallpaper)
        column.addView(wallpapers(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = style.dp(6) })

        section(R.string.desk_settings_touchpad)
        row(R.string.desk_settings_speed) {
            slider(DeskPrefs.POINTER_SPEEDS, (prefs.pointerSpeed * 100).roundToInt()) {
                prefs.pointerSpeed = it / 100f
                host.tuningChanged()
            }
        }
        row(R.string.desk_settings_natural) {
            toggle(prefs.naturalScroll) {
                prefs.naturalScroll = it
                host.tuningChanged()
            }
        }

        section(R.string.desk_settings_mouse)
        row(R.string.desk_settings_speed) {
            slider(DeskPrefs.POINTER_SPEEDS, (prefs.mouseSpeed * 100).roundToInt()) { prefs.mouseSpeed = it / 100f }
        }
        row(R.string.desk_settings_acceleration, s(R.string.desk_settings_acceleration_note)) {
            toggle(prefs.mouseAcceleration) { prefs.mouseAcceleration = it }
        }

        section(R.string.desk_shots)
        row(R.string.desk_shot_copies) { toggle(prefs.shotCopies) { prefs.shotCopies = it } }
        row(R.string.desk_shot_card) { toggle(prefs.shotCard) { prefs.shotCard = it } }
        note(s(R.string.desk_shot_keys))

        section(R.string.desk_settings_phone)
        row(R.string.desk_settings_phone_screen, s(R.string.desk_settings_phone_note)) {
            segmented(
                listOf(DeskPrefs.PHONE_KEEP to s(R.string.desk_phone_keep), DeskPrefs.PHONE_DIM to s(R.string.desk_phone_dim), DeskPrefs.PHONE_OFF to s(R.string.desk_phone_off)),
                prefs.phoneScreen,
            ) {
                prefs.phoneScreen = it
                host.phoneScreenChanged()
                build()
            }
        }
        row(R.string.desk_settings_power, if (host.shell.up) s(R.string.desk_settings_power_note) else s(R.string.desk_need_shell_short)) {
            segmented(
                listOf(DeskPrefs.POWER_SCREEN to s(R.string.desk_power_screen), DeskPrefs.POWER_USUAL to s(R.string.desk_power_usual)),
                prefs.powerKey,
                enabled = host.shell.up,
            ) {
                prefs.powerKey = it
                host.applyPowerKey()
            }
        }
        row(R.string.desk_settings_screensaver, s(R.string.desk_settings_screensaver_note)) {
            toggle(prefs.noScreensaver, enabled = host.shell.up) {
                prefs.noScreensaver = it
                host.applyScreensaver(true)
            }
        }

        section(R.string.desk_settings_sound)
        if (host.shell.up) {
            val outputs = host.sound.outputs()
            row(R.string.desk_settings_output) {
                val box = LinearLayout(context).apply { minimumHeight = style.dp(30) }
                thread(name = "desk-sound") {
                    val now = host.sound.current()
                    box.post {
                        box.addView(
                            chooser(outputs, now) { id ->
                                thread(name = "desk-sound") {
                                    host.shell.audio(id)
                                    box.post {
                                        build()
                                    }
                                }
                            },
                        )
                    }
                }
                box
            }
            row(R.string.desk_settings_microphone) {
                chooser(host.sound.microphones(), host.sound.microphone()) {
                    host.sound.chooseMicrophone(it)
                    build()
                }
            }
            row(R.string.desk_mic_test, s(R.string.desk_mic_test_note)) { MicrophoneCheck(screen) { label, click -> pill(label, false, click) } }
        } else {
            note(s(R.string.desk_need_shell))
        }

        section(R.string.desk_settings_shell)
        val starter = host.starter
        val state = starter.state
        note(
            when {
                host.shell.up -> s(R.string.desk_shell_running)
                state == dev.omalauncher.desk.shell.ShellStarter.State.STARTING -> s(R.string.desk_shell_starting)
                state == dev.omalauncher.desk.shell.ShellStarter.State.PAIRING -> s(R.string.desk_shell_pairing)
                else -> s(R.string.desk_shell_stopped)
            },
        )
        starter.problem?.takeIf { !host.shell.up }?.let { note(it) }
        if (host.shell.up && !starter.paired) {
            note(s(R.string.desk_shell_unpaired))
            note(s(R.string.desk_shell_pair_steps))
            column.addView(pill(s(R.string.desk_shell_pair_now), true) { host.pairShell() }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, style.dp(30)).apply { topMargin = style.dp(10) })
        }
        if (!host.shell.up) {
            if (!starter.paired || state == dev.omalauncher.desk.shell.ShellStarter.State.NEED_PAIRING) note(s(R.string.desk_shell_pair_steps))
            column.addView(pill(s(if (starter.paired) R.string.desk_shell_start else R.string.desk_shell_pair), true) { host.startShell(byUser = true) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, style.dp(30)).apply { topMargin = style.dp(10) })
            note(s(R.string.desk_shell_how))
            val command = host.adbCommand()
            val code = style.text(command, 12f, style.text).apply {
                isSingleLine = false
                typeface = android.graphics.Typeface.MONOSPACE
                background = style.round(0x22FFFFFF, 8f, style.line)
                setPadding(style.dp(12), style.dp(10), style.dp(12), style.dp(10))
            }
            column.addView(code, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = style.dp(8) })
            column.addView(pill(s(R.string.desk_copy_command), false) {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("adb", command))
                screen.showNotice(s(R.string.desk_copied))
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, style.dp(30)).apply { topMargin = style.dp(10) })
        }
    }

    private fun section(id: Int): View {
        val t = style.text(s(id), 12f, style.accent, bold = true)
        t.setPadding(0, style.dp(if (column.childCount == 0) 0 else 22), 0, style.dp(6))
        column.addView(t)
        return t
    }

    private fun note(text: String) {
        val t = style.text(text, 12.5f, style.textDim).apply { isSingleLine = false }
        column.addView(t, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = style.dp(4) })
    }

    private fun row(
        label: Int,
        hint: String? = null,
        control: () -> View,
    ) = row(s(label), hint, control)

    private fun row(
        label: String,
        hint: String?,
        control: () -> View,
    ) {
        val r = LinearLayout(context)
        r.gravity = Gravity.CENTER_VERTICAL
        r.background = style.round(0x0DFFFFFF, 10f)
        r.setPadding(style.dp(14), style.dp(10), style.dp(10), style.dp(10))
        val texts = LinearLayout(context)
        texts.orientation = LinearLayout.VERTICAL
        texts.addView(style.text(label, 13.5f, style.text))
        if (hint != null) texts.addView(style.text(hint, 11.5f, style.textDim).apply { isSingleLine = false }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = style.dp(3) })
        r.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = style.dp(12) })
        r.addView(control())
        column.addView(r, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = style.dp(6) })
    }

    override fun restyled(): DeskContent {
        if (context !== screen.ui) return SettingsContent(screen, icon)
        build()
        return this
    }

    private fun wallpapers(): View {
        val tiles = WrapLayout(context, style.dp(10))
        fun pick(key: String) {
            prefs.wallpaper = key
            screen.loadWallpaper()
            build()
        }
        tiles.addView(tile(DeskPrefs.WALLPAPER_THEME, s(R.string.desk_wallpaper_theme), ::pick))
        val shown = host.runtime.themes.backdrop?.name
        for (f in host.wallpapers.themed()) if (f.name != shown) tiles.addView(tile(DeskPrefs.WALLPAPER_BACKGROUND + f.name, null, ::pick))
        if (host.wallpapers.own.isFile) tiles.addView(tile(DeskPrefs.WALLPAPER_FILE, null, ::pick))
        tiles.addView(
            FrameLayout(context).apply {
                background = style.round(0x14FFFFFF, 10f, style.line)
                val inside = LinearLayout(context)
                inside.orientation = LinearLayout.VERTICAL
                inside.gravity = Gravity.CENTER
                inside.addView(android.widget.ImageView(context).apply { setImageDrawable(Glyph(Glyph.Kind.PLUS, style.text)) }, LinearLayout.LayoutParams(style.dp(22), style.dp(22)))
                val name =
                    style.text(s(R.string.desk_wallpaper_pick), 11f, style.textDim).apply {
                        isSingleLine = false
                        maxLines = 2
                        gravity = Gravity.CENTER
                    }
                inside.addView(name, LinearLayout.LayoutParams(style.dp(TILE_WIDTH - 12), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = style.dp(4) })
                addView(inside, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                setOnClickListener {
                    if (host.activity?.pickWallpaper() == true) screen.showNotice(s(R.string.desk_wallpaper_on_phone))
                }
                layoutParams = android.view.ViewGroup.LayoutParams(style.dp(TILE_WIDTH), style.dp(TILE_HEIGHT))
            },
        )
        for (key in DeskWallpapers.GRADIENTS.keys + DeskWallpapers.COLORS) tiles.addView(tile(key, null, ::pick))
        return tiles
    }

    private fun tile(
        key: String,
        label: String?,
        pick: (String) -> Unit,
    ): View {
        val on = prefs.wallpaper == key
        val box = FrameLayout(context)
        val inset = style.dp(3)
        box.setPadding(inset, inset, inset, inset)
        box.background = style.round(if (on) style.accent else 0, 12f)
        val picture = android.widget.ImageView(context)
        picture.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
        picture.background = style.round(0xFF26272D.toInt(), 9f)
        picture.clipToOutline = true
        box.addView(picture, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        if (host.wallpapers.fileOf(key) == null) {
            picture.setImageDrawable(host.wallpapers.painted(key))
        } else {
            thread(name = "desk-wallpaper") {
                val small = host.wallpapers.picture(key, style.dp(TILE_WIDTH))
                picture.post { picture.setImageDrawable(small) }
            }
        }
        if (label != null) {
            box.addView(
                style.text(label, 11f, 0xFFFFFFFF.toInt(), bold = true).apply {
                    background = style.round(0x99000000.toInt(), 5f)
                    setPadding(style.dp(6), style.dp(3), style.dp(6), style.dp(3))
                },
                FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { setMargins(style.dp(6), 0, 0, style.dp(6)) },
            )
        }
        box.contentDescription = label ?: s(R.string.desk_wallpaper)
        box.setOnClickListener { pick(key) }
        box.layoutParams = android.view.ViewGroup.LayoutParams(style.dp(TILE_WIDTH), style.dp(TILE_HEIGHT))
        return box
    }

    private fun slider(
        range: IntRange,
        value: Int,
        live: (Int) -> Unit = {},
        done: (Int) -> Unit,
    ): View {
        val box = LinearLayout(context)
        box.gravity = Gravity.CENTER_VERTICAL
        val number = style.text("$value%", 12.5f, style.textDim)
        number.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        val slider =
            DeskSlider(style, range, DeskPrefs.SCALE_STEP, value, {
                number.text = "$it%"
                live(it)
            }, done)
        box.addView(slider, LinearLayout.LayoutParams(style.dp(220), style.dp(26)))
        box.addView(number, LinearLayout.LayoutParams(style.dp(44), LinearLayout.LayoutParams.WRAP_CONTENT))
        return box
    }

    private fun chooser(
        devices: List<DeskSound.Device>,
        selected: Int,
        pick: (Int) -> Unit,
    ): View {
        lateinit var button: TextView
        button =
            pill((devices.firstOrNull { it.id == selected } ?: devices.first()).label, false) {
                screen.showMenu(devices.map { d -> MenuItem(d.label, checked = d.id == selected) { pick(d.id) } }, screen.anchorOf(button))
            }
        button.setCompoundDrawables(null, null, Glyph(Glyph.Kind.DOWN, style.textDim).apply { setBounds(0, 0, style.dp(14), style.dp(14)) }, null)
        button.compoundDrawablePadding = style.dp(6)
        button.maxWidth = style.dp(CHOOSER_WIDTH)
        button.minHeight = style.dp(30)
        return button
    }

    private fun chooser(
        options: List<Pair<String, String>>,
        selected: String,
        pick: (String) -> Unit,
    ): View {
        lateinit var button: TextView
        button =
            pill(options.firstOrNull { it.first == selected }?.second ?: options.first().second, false) {
                screen.showMenu(options.map { (value, label) -> MenuItem(label, checked = value == selected) { pick(value) } }, screen.anchorOf(button))
            }
        button.setCompoundDrawables(null, null, Glyph(Glyph.Kind.DOWN, style.textDim).apply { setBounds(0, 0, style.dp(14), style.dp(14)) }, null)
        button.compoundDrawablePadding = style.dp(6)
        button.maxWidth = style.dp(CHOOSER_WIDTH)
        button.minHeight = style.dp(30)
        return button
    }

    private fun segmented(
        options: List<Pair<String, String>>,
        selected: String,
        enabled: Boolean = true,
        pick: (String) -> Unit,
    ): View {
        val box = LinearLayout(context)
        box.background = style.round(0x22000000, 8f, style.line)
        box.setPadding(style.dp(2), style.dp(2), style.dp(2), style.dp(2))
        for ((value, label) in options) {
            val on = value == selected
            val t = style.text(label, 12f, if (!enabled) style.textFaint else if (on) 0xFFFFFFFF.toInt() else style.text, bold = on)
            t.gravity = Gravity.CENTER
            t.setPadding(style.dp(10), 0, style.dp(10), 0)
            t.background = style.round(if (on) style.accent else 0, 6f)
            if (enabled && !on) {
                style.hoverable(t, 6f)
                t.setOnClickListener {
                    pick(value)
                    if (box.isAttachedToWindow) build()
                }
            }
            box.addView(t, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, style.dp(26)))
        }
        return box
    }

    private fun toggle(
        value: Boolean,
        enabled: Boolean = true,
        change: (Boolean) -> Unit,
    ): View {
        val track = FrameLayout(context)
        val knob = View(context)
        var on = value
        fun paint() {
            track.background = style.round(if (!enabled) 0x22FFFFFF else if (on) style.accent else 0x33FFFFFF, 11f)
            knob.background = style.round(if (enabled) 0xFFFFFFFF.toInt() else 0xFF888888.toInt(), 9f)
            (knob.layoutParams as FrameLayout.LayoutParams).gravity = (if (on) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL
            knob.requestLayout()
        }
        track.addView(knob, FrameLayout.LayoutParams(style.dp(18), style.dp(18)).apply { setMargins(style.dp(2), 0, style.dp(2), 0) })
        track.layoutParams = LinearLayout.LayoutParams(style.dp(40), style.dp(22))
        paint()
        if (enabled) {
            track.setOnClickListener {
                on = !on
                paint()
                change(on)
            }
        }
        return track
    }

    private fun pill(
        label: String,
        primary: Boolean,
        click: () -> Unit,
    ): TextView =
        style.text(label, 12.5f, if (primary) 0xFFFFFFFF.toInt() else style.text, bold = true).apply {
            gravity = Gravity.CENTER
            background = style.round(if (primary) style.accent else 0x22FFFFFF, 8f)
            setPadding(style.dp(14), 0, style.dp(14), 0)
            setOnClickListener { click() }
        }

    companion object {
        private const val CHOOSER_WIDTH = 320
        private const val TILE_WIDTH = 132
        private const val TILE_HEIGHT = 78
    }
}

package dev.omalauncher

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.InputDevice
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import dev.omalauncher.desk.shell.DeskProtocol
import dev.omalauncher.ui.systemKeys
import dev.omalauncher.ui.ExtraKeys
import dev.omalauncher.ui.ImagePicker
import dev.omalauncher.ui.LeftToRight
import dev.omalauncher.ui.extraKeysWanted
import dev.omalauncher.ui.desk.DeskHost
import dev.omalauncher.ui.desk.DeskPrefs
import dev.omalauncher.ui.desk.DeskScreen
import dev.omalauncher.desk.input.FocusShare
import dev.omalauncher.desk.input.PadGesture
import dev.omalauncher.desk.input.PadOutput
import dev.omalauncher.desk.input.PadScheduler
import dev.omalauncher.desk.input.PadTuning
import dev.omalauncher.desk.input.Touchpad
import dev.omalauncher.ui.desk.chrome.DeskStyle
import dev.omalauncher.ui.desk.chrome.Glyph
import kotlin.concurrent.thread

class DeskActivity :
    ComponentActivity(),
    PadOutput {
    private lateinit var host: DeskHost
    private lateinit var style: DeskStyle
    private val main = Handler(Looper.getMainLooper())
    private val tuning = PadTuning()
    private lateinit var touchpad: Touchpad
    private lateinit var status: TextView
    private lateinit var shellChip: TextView
    private lateinit var hint: TextView
    private lateinit var keys: EditText
    private lateinit var padView: View
    private val inputs by lazy { getSystemService(android.hardware.input.InputManager::class.java) }
    private val mice =
        object : android.hardware.input.InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(id: Int) = captureMouse()

            override fun onInputDeviceRemoved(id: Int) = captureMouse()

            override fun onInputDeviceChanged(id: Int) = captureMouse()
        }
    private var screen: DeskScreen? = null
    private val focusShare = FocusShare(this, { e -> hardwareKey(e) }) { screen?.back() }
    private val imagePicker = ImagePicker(this) { host.runtime }
    private var darkened = false
    private lateinit var cover: View
    private var clearing = false
    private val xs = FloatArray(10)
    private val ys = FloatArray(10)

    private val scheduler =
        object : PadScheduler {
            override fun post(
                delayMs: Long,
                task: () -> Unit,
            ): Any {
                val r = Runnable(task)
                main.postDelayed(r, delayMs)
                return r
            }

            override fun cancel(token: Any?) {
                (token as? Runnable)?.let(main::removeCallbacks)
            }
        }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val runtime = (application as App).runtime
        runtime.start()
        host = runtime.desk
        host.activity = this
        style = DeskStyle(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = BACKGROUND
        window.navigationBarColor = BACKGROUND
        tune()
        touchpad = Touchpad(tuning, this, scheduler)
        requestedOrientation = orientation()
        buildViews()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { screen?.back() ?: finish() }
        }
        monitorChanged()
        shellChanged()
        if (!host.shell.up && host.starter.paired) host.startShell(byUser = false)
        inputs.registerInputDeviceListener(mice, main)
    }

    private fun mouseConnected() =
        InputDevice.getDeviceIds().any { id ->
            InputDevice.getDevice(id)?.let { !it.isVirtual && it.isExternal && it.supportsSource(InputDevice.SOURCE_MOUSE) } == true
        }

    private fun captureMouse() {
        if (!::padView.isInitialized) return
        val wanted = resumed && screen != null && hasWindowFocus() && mouseConnected()
        if (wanted == padView.hasPointerCapture()) return
        if (wanted) {
            if (!keys.hasFocus()) {
                padView.isFocusable = true
                padView.requestFocus()
            }
            (if (keys.hasFocus()) keys else padView).requestPointerCapture()
        } else {
            padView.releasePointerCapture()
            keys.releasePointerCapture()
        }
    }

    private fun mouse(e: MotionEvent): Boolean {
        val s = screen ?: return false
        wake()
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_HOVER_MOVE -> {
                val speed = host.prefs.pointerSpeed
                for (i in 0 until e.historySize) s.move(e.getHistoricalX(i) * speed, e.getHistoricalY(i) * speed)
                s.move(e.x * speed, e.y * speed)
            }
            MotionEvent.ACTION_BUTTON_PRESS -> MOUSE_BUTTONS[e.actionButton]?.let { s.button(it, true) }
            MotionEvent.ACTION_BUTTON_RELEASE -> MOUSE_BUTTONS[e.actionButton]?.let { s.button(it, false) }
            MotionEvent.ACTION_SCROLL -> s.scroll(e.getAxisValue(MotionEvent.AXIS_HSCROLL), e.getAxisValue(MotionEvent.AXIS_VSCROLL))
        }
        return true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        captureMouse()
    }

    private fun orientation() = if (host.prefs.padSideways) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT

    @SuppressLint("ClickableViewAccessibility")
    private fun buildViews() {
        val sideways = sideways()
        val column = LinearLayout(this)
        column.orientation = LinearLayout.VERTICAL
        column.setBackgroundColor(BACKGROUND)
        val pad =
            object : View(this) {
                override fun onTouchEvent(e: MotionEvent): Boolean {
                    pad(e)
                    return true
                }
            }
        pad.background = style.round(0xFF17171B.toInt(), 22f, 0x14FFFFFF)
        padView = pad
        pad.setOnCapturedPointerListener { _, e -> mouse(e) }
        val padBox = FrameLayout(this)
        padBox.addView(pad, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        hint = style.text(getString(R.string.desk_pad_hint), 13f, 0xFF4A4A52.toInt())
        hint.isSingleLine = false
        hint.gravity = Gravity.CENTER
        hint.setLineSpacing(style.dp(4).toFloat(), 1f)
        padBox.addView(hint, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply { setMargins(style.dp(30), 0, style.dp(30), 0) })
        val state = LinearLayout(this)
        state.gravity = Gravity.CENTER
        status = style.text("", 12f, 0xFF5C5C66.toInt())
        state.addView(status, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        shellChip = style.text("", 12f, 0xFF5C5C66.toInt())
        state.addView(shellChip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = style.dp(12) })
        padBox.addView(state, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply { topMargin = style.dp(14) })
        val main = LinearLayout(this)
        main.orientation = if (sideways) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val gap = style.dp(6)
        main.addView(padBox, (if (sideways) LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f) else LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)).apply { setMargins(gap, gap, if (sideways) 0 else gap, gap) })
        val row = LinearLayout(this)
        row.orientation = if (sideways) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if (sideways) row.setPadding(gap, style.dp(3), gap, style.dp(3)) else row.setPadding(style.dp(3), 0, style.dp(3), gap)
        row.addView(button(sideways, Glyph.Kind.BACK, R.string.desk_pad_back) { screen?.back() })
        row.addView(button(sideways, Glyph.Kind.KEYBOARD, R.string.desk_pad_keyboard) { askKeyboard() })
        row.addView(button(sideways, Glyph.Kind.WINDOWS, R.string.desk_pad_windows) { screen?.openOverview() })
        row.addView(button(sideways, Glyph.Kind.GRID, R.string.desk_apps) { screen?.toggleLaunchpad() })
        row.addView(button(sideways, Glyph.Kind.SCREEN, R.string.desk_pad_screen) { dark(true) })
        row.addView(
            button(sideways, Glyph.Kind.ROTATE, R.string.desk_pad_turn) {
                host.prefs.padSideways = !host.prefs.padSideways
                requestedOrientation = orientation()
            },
        )
        main.addView(row, if (sideways) LinearLayout.LayoutParams(style.dp(76), LinearLayout.LayoutParams.MATCH_PARENT) else LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        column.addView(main, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        keys = EditText(this)
        keys.setOnCapturedPointerListener { _, e -> mouse(e) }
        keys.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        keys.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        keys.alpha = 0.01f
        keys.addTextChangedListener(
            object : TextWatcher {
                override fun beforeTextChanged(
                    s: CharSequence,
                    start: Int,
                    count: Int,
                    after: Int,
                ) = Unit

                override fun onTextChanged(
                    s: CharSequence,
                    start: Int,
                    before: Int,
                    count: Int,
                ) {
                    if (!clearing && count > 0) screen?.text(s.subSequence(start, start + count))
                }

                override fun afterTextChanged(e: Editable) {
                    if (clearing || e.isEmpty()) return
                    clearing = true
                    e.clear()
                    clearing = false
                }
            },
        )
        keys.setOnKeyListener { _, code, e ->
            if (code == KeyEvent.KEYCODE_DEL || code == KeyEvent.KEYCODE_ENTER) {
                screen?.softKey(e)
                true
            } else {
                false
            }
        }
        column.addView(keys, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1))
        val bar = ComposeView(this)
        bar.setContent { LeftToRight { if (extraKeysWanted()) ExtraKeys(host.runtime, desk = true) } }
        column.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        ViewCompat.setOnApplyWindowInsetsListener(column) { _, insets ->
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val bars =
                when {
                    !sideways -> insets.getInsets(WindowInsetsCompat.Type.systemBars())
                    keyboard > 0 -> insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars())
                    else -> Insets.NONE
                }
            column.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard))
            row.visibility = if (sideways && keyboard > 0) View.GONE else View.VISIBLE
            insets
        }
        setContentView(column)
        cover =
            object : View(this) {
                override fun onTouchEvent(e: MotionEvent): Boolean {
                    pad(e)
                    return true
                }
            }
        cover.setBackgroundColor(0xFF000000.toInt())
        cover.visibility = if (darkened) View.VISIBLE else View.GONE
        bars()
        addContentView(cover, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        touchpad.cancel()
        buildViews()
        monitorChanged()
        shellChanged()
    }

    private var microphoneAnswer: ((Boolean) -> Unit)? = null

    fun askMicrophone(answer: (Boolean) -> Unit): Boolean {
        microphoneAnswer = answer
        requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), ASK_MICROPHONE)
        return true
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != ASK_MICROPHONE) return
        microphoneAnswer?.invoke(grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED)
        microphoneAnswer = null
    }

    fun pickWallpaper(): Boolean =
        runCatching {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), PICK_WALLPAPER)
        }.isSuccess

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != PICK_WALLPAPER || resultCode != RESULT_OK) return
        thread(name = "desk-wallpaper") {
            val ok = host.wallpapers.keep(uri)
            runOnUiThread { host.wallpaperPicked(ok) }
        }
    }

    fun askNotifications() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private fun button(
        sideways: Boolean,
        kind: Glyph.Kind,
        label: Int,
        click: () -> Unit,
    ): View {
        val b = LinearLayout(this)
        b.orientation = LinearLayout.VERTICAL
        b.gravity = Gravity.CENTER
        b.background = style.pressable(0xFF1D1D22.toInt(), 14f)
        b.addView(ImageView(this).apply { setImageDrawable(Glyph(kind, style.text)) }, LinearLayout.LayoutParams(style.dp(22), style.dp(22)))
        b.addView(style.text(getString(label), 10f, style.textDim).apply { gravity = Gravity.CENTER }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = style.dp(4) })
        b.setOnClickListener { click() }
        b.layoutParams =
            if (sideways) {
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply { setMargins(0, style.dp(3), 0, style.dp(3)) }
            } else {
                LinearLayout.LayoutParams(0, style.dp(56), 1f).apply { setMargins(style.dp(3), 0, style.dp(3), 0) }
            }
        return b
    }

    fun tune() {
        tuning.density = resources.displayMetrics.density
        tuning.longPressMs = ViewConfiguration.getLongPressTimeout().toLong()
        tuning.doubleTapMs = ViewConfiguration.getDoubleTapTimeout().toLong()
        tuning.speed = host.prefs.pointerSpeed
        tuning.naturalScroll = host.prefs.naturalScroll
    }

    private fun pad(e: MotionEvent) {
        val n = minOf(e.pointerCount, xs.size)
        for (i in 0 until n) {
            xs[i] = e.getX(i)
            ys[i] = e.getY(i)
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN) wake()
        touchpad.touch(e.actionMasked, e.eventTime, n, xs, ys, e.actionIndex)
    }

    private val leave = Runnable { finishAndRemoveTask() }

    fun monitorChanged() {
        val monitor = host.monitor()
        if (monitor == null) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val wasDark = darkened
            if (screen != null) main.postDelayed(leave, LEAVE_AFTER_MS)
            host.monitorMode.goBack()
            screen?.dismiss()
            screen = null
            host.screen = null
            status.text = getString(R.string.desk_no_monitor)
            hint.text = getString(R.string.desk_no_monitor_hint)
            if (wasDark && host.shell.up) thread(name = "desk-sleep") { host.shell.sleep() }
            dark(false)
            host.applyScreensaver(false)
            return
        }
        main.removeCallbacks(leave)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        status.text = monitor.name
        hint.text = getString(R.string.desk_pad_hint)
        if (screen?.display?.displayId != monitor.displayId) {
            screen?.dismiss()
            val s = DeskScreen(host, this, monitor)
            screen = s
            host.screen = s
            s.show()
            s.typing(resumed)
            host.applyScreensaver(true)
            applyPhoneScreen()
        }
    }

    fun shellChanged() {
        val up = host.shell.up
        val starting = host.starter.state == dev.omalauncher.desk.shell.ShellStarter.State.STARTING || host.starter.state == dev.omalauncher.desk.shell.ShellStarter.State.PAIRING
        shellChip.text = getString(if (up) R.string.desk_shell_chip_on else if (starting) R.string.desk_shell_chip_starting else R.string.desk_shell_chip_off)
    }

    private val idle = Runnable { dark(true) }
    private var resumed = false
    private var darkOnResume = false

    fun powerPressed() {
        when {
            darkened -> {
                dark(false)
                wake()
            }
            resumed -> {
                main.removeCallbacks(idle)
                dark(true)
            }
            else -> {
                darkOnResume = true
                host.open()
            }
        }
    }

    fun applyPhoneScreen() {
        main.removeCallbacks(idle)
        if (screen == null) return
        when (host.prefs.phoneScreen) {
            DeskPrefs.PHONE_OFF -> dark(true)
            DeskPrefs.PHONE_DIM -> main.postDelayed(idle, IDLE_MS)
        }
    }

    private fun wake() {
        main.removeCallbacks(idle)
        if (host.prefs.phoneScreen != DeskPrefs.PHONE_KEEP && screen != null) main.postDelayed(idle, IDLE_MS)
    }

    private fun dark(on: Boolean) {
        if (on && screen == null || darkened == on) return
        darkened = on
        tuning.doubleTapWakes = on
        touchpad.cancel()
        cover.visibility = if (on) View.VISIBLE else View.GONE
        window.attributes = window.attributes.apply { screenBrightness = if (on) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_OFF else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        bars()
        if (on) screen?.showNotice(getString(R.string.desk_phone_dark))
    }

    private fun sideways() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun bars() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R) return
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        window.insetsController?.let {
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (darkened || sideways()) it.hide(WindowInsets.Type.systemBars()) else it.show(WindowInsets.Type.systemBars())
        }
    }

    fun askKeyboard() {
        typingContent()?.pressField() ?: showKeys()
    }

    private fun typingContent() = screen?.takeIf { !it.typing }?.top()?.content?.takeIf { it.typesByItself }

    private fun showKeys() {
        keys.requestFocus()
        WindowCompat.getInsetsController(window, keys).show(WindowInsetsCompat.Type.ime())
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        return hardwareKey(event) || super.dispatchKeyEvent(event)
    }

    fun hardwareKey(event: KeyEvent): Boolean {
        val s = screen ?: return false
        val code = event.keyCode
        if (code in systemKeys) return false
        if (event.device?.isVirtual != false) return false
        wake()
        if (event.device?.name == DeskProtocol.KEYBOARD_NAME) return s.top()?.content?.key(event) ?: false
        s.key(event)
        return true
    }

    fun shareFocus() {
        val content = typingContent()?.takeIf { resumed }
        focusShare.pass(content != null)
        if (content != null) content.takeFocus() else if (resumed) host.shell.focusTask(taskId)
    }

    override fun move(
        dx: Float,
        dy: Float,
    ) {
        screen?.move(dx, dy)
    }

    override fun button(
        button: Int,
        down: Boolean,
    ) {
        screen?.button(button, down)
    }

    override fun scroll(
        horizontal: Float,
        vertical: Float,
    ) {
        screen?.scroll(horizontal, vertical)
    }

    override fun gesture(gesture: PadGesture) {
        if (gesture == PadGesture.DOUBLE_TAP) {
            dark(false)
            wake()
            return
        }
        screen?.gesture(gesture)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        monitorChanged()
        screen?.typing(true)
        shareFocus()
        host.runtime.keyboard.imagePicker = imagePicker
        shellChanged()
        if (darkOnResume) dark(true)
        darkOnResume = false
        captureMouse()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        screen?.typing(false)
        focusShare.pass(false)
        main.removeCallbacks(idle)
        dark(false)
        touchpad.cancel()
    }

    override fun onDestroy() {
        inputs.unregisterInputDeviceListener(mice)
        main.removeCallbacks(idle)
        main.removeCallbacks(leave)
        dark(false)
        host.applyScreensaver(false)
        host.monitorMode.goBack()
        screen?.dismiss()
        screen = null
        host.screen = null
        if (host.activity === this) host.activity = null
        if (host.runtime.keyboard.imagePicker === imagePicker) host.runtime.keyboard.imagePicker = null
        super.onDestroy()
    }

    companion object {
        private const val LEAVE_AFTER_MS = 1000L
        const val BACKGROUND = 0xFF0E0E11.toInt()
        const val IDLE_MS = 30_000L
        const val PICK_WALLPAPER = 2
        const val ASK_MICROPHONE = 3
        private val MOUSE_BUTTONS =
            mapOf(
                MotionEvent.BUTTON_PRIMARY to Touchpad.BUTTON_PRIMARY,
                MotionEvent.BUTTON_SECONDARY to Touchpad.BUTTON_SECONDARY,
                MotionEvent.BUTTON_TERTIARY to Touchpad.BUTTON_TERTIARY,
            )
    }
}

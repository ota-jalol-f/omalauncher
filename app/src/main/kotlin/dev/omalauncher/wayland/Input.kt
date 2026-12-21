package dev.omalauncher.wayland

import android.os.SystemClock
import android.util.Log
import java.io.File

const val BTN_LEFT = 0x110
const val BTN_RIGHT = 0x111
const val BTN_MIDDLE = 0x112

const val AXIS_SOURCE_WHEEL = 0
const val AXIS_SOURCE_FINGER = 1

internal const val MOD_SHIFT = 1
internal const val MOD_LOCK = 2
internal const val MOD_CTRL = 4
internal const val MOD_ALT = 8
internal const val MOD_SUPER = 64
internal const val MOD_NUM = 16
internal const val MOD_LEVEL3 = 128

class Input(
    private val server: WaylandServer,
) {
    private val keyboards = mutableListOf<KeyboardResource>()
    private var keymap: Keymap? = null

    var pointerFocus: Surface? = null
        private set
    var keyboardFocus: Surface? = null
        private set

    private val pressedKeys = linkedSetOf<Int>()
    private var depressedMods = 0
    private var lockedMods = 0
    private var group = 0
    private var layout: KeyLayout? = null

    private fun now() = SystemClock.uptimeMillis().toInt()

    fun setKeymap(path: String) {
        val file = File(path)
        keymap =
            try {
                Keymap(file.readText().trimEnd('\u0000'), file.resolveSibling("keymaps"))
            } catch (e: Exception) {
                Log.w("wl.input", "cannot load keymap $path", e)
                return
            }
        layout?.let { keymap?.use(it) }
        keyboards.forEach(::sendKeymap)
    }

    private fun sendKeymap(k: KeyboardResource) {
        val file = keymap?.file ?: return
        val fd = Native.openReadOnly(file.path)
        if (fd < 0) {
            Log.w("wl.input", "cannot open keymap $file: $fd")
            return
        }
        k.send(k.event(0).uint(1).fd(fd, close = true).uint(file.length().toInt()))
    }

    fun commitText(text: String) {
        val focus = keyboardFocus
        if (focus != null) {
            val fields = textInputsOf(focus.client).filter { it.enabled }
            val older = focus.client.all(TextInputV1::class.java).filter { it.active === focus }
            if (fields.isNotEmpty() || older.isNotEmpty()) {
                fields.forEach { it.commit(text) }
                older.forEach { it.commit(text) }
                return
            }
        }
        text.codePoints().forEach(::typeCodePoint)
    }

    fun typeCodePoint(codePoint: Int) {
        val map = keymap ?: return
        val (code, changed) = map.slotFor(codePoint)
        if (changed) keyboards.forEach(::sendKeymap)
        key(code, true)
        key(code, false)
    }

    fun hardware(
        layout: KeyLayout?,
        capsLock: Boolean,
        numLock: Boolean,
    ) {
        val locks = (if (capsLock) MOD_LOCK else 0) or (if (numLock) MOD_NUM else 0)
        val group = if (layout == null) 0 else 1
        if (layout != null && layout != this.layout) {
            if (keymap?.use(layout) == true) keyboards.forEach(::sendKeymap)
            this.layout = layout
        } else if (group == this.group && locks == lockedMods) {
            return
        }
        this.group = group
        lockedMods = locks
        keyboardFocus?.let { keyboardsOf(it.client).forEach(::sendModifiers) }
    }

    private fun modifierBit(code: Int) = if (code == Keys.KEY_RIGHTALT && group == 1 && layout?.deep == true) MOD_LEVEL3 else Keys.modifierBit(code)

    fun addKeyboard(k: KeyboardResource) {
        keyboards += k
        sendKeymap(k)
        // wl_keyboard: rate 0 disables client-side repeat. Under proot a client can stall long enough for
        // its repeat timer to fire many times before it sees the release.
        if (k.version >= 4) k.send(k.event(5).int(0).int(0))
        val focus = keyboardFocus
        if (focus != null && focus.client === k.client) {
            k.send(k.event(1).uint(server.nextSerial()).obj(focus.id).ints(IntArray(0)))
            sendModifiers(k)
        }
    }

    fun removeKeyboard(k: KeyboardResource) {
        keyboards -= k
    }

    private fun keyboardsOf(client: Client) = client.all(KeyboardResource::class.java)

    private fun textInputsOf(client: Client) = client.all(TextInput::class.java)

    fun addTextInput(t: TextInput) {
        val focus = keyboardFocus
        if (focus != null && focus.client === t.client) t.enter(focus)
    }

    fun textFieldChanged(
        client: Client,
        editing: Boolean,
    ) {
        if (keyboardFocus?.client === client) server.windowManager.textFieldChanged(editing)
    }

    fun inputPanelAsked(client: Client) {
        if (keyboardFocus?.client === client) server.windowManager.inputPanelAsked()
    }

    fun textCursor(surface: Surface): IntArray? {
        if (keyboardFocus !== surface) return null
        return textInputsOf(surface.client).firstNotNullOfOrNull { it.cursor }
    }

    var cursor: Cursor = Cursor.Default
        private set

    var cursorChanged: (Cursor) -> Unit = {}

    fun setCursor(
        client: Client,
        next: Cursor,
    ) {
        if (pointerFocus?.client !== client || drag != null) return
        showCursor(next)
    }

    private fun showCursor(next: Cursor) {
        if (next == cursor) return
        cursor = next
        ((next as? Cursor.Picture)?.surface?.role as? CursorSurface)?.onChange = { if (cursor === next) cursorChanged(next) }
        cursorChanged(next)
    }

    var drag: Drag? = null
        private set

    var dragChanged: (Surface?) -> Unit = {}

    private var buttonsDown = 0

    fun startDrag(
        source: DataSource?,
        origin: Surface,
        icon: Surface?,
    ) {
        if (buttonsDown == 0 || pointerFocus?.client !== origin.client) {
            source?.cancel()
            return
        }
        val focus = pointerFocus
        val (x, y) = lastX to lastY
        pointerMotion(null, 0f, 0f)
        drag = Drag(server, source, origin.client, icon).also { it.motion(focus, x, y) }
        if (icon != null && icon.role == null) icon.role = CursorSurface().also { it.onChange = { if (drag?.icon === icon) dragChanged(icon) } }
        dragChanged(icon)
    }

    private fun endDrag() {
        drag = null
        dragChanged(null)
    }

    fun sourceDestroyed(source: DataSource) {
        val d = drag ?: return
        if (!d.carries(source)) return
        d.sourceGone()
        endDrag()
    }

    val holds = ArrayList<PointerHold>()

    var lockChanged: (Boolean) -> Unit = {}

    var locked = false
        private set

    fun addHold(hold: PointerHold) {
        holds += hold
        applyHolds()
    }

    fun removeHold(hold: PointerHold) {
        holds -= hold
        applyHolds()
    }

    private fun applyHolds() {
        for (h in holds) h.activate(h.surface === pointerFocus && server.toplevelOf(h.surface)?.surface === keyboardFocus && keyboardFocus != null)
        val now = holds.any { it.active && it.locks }
        if (now == locked) return
        locked = now
        lockChanged(now)
    }

    fun relativeMotion(
        dx: Float,
        dy: Float,
    ) {
        val s = pointerFocus ?: return
        val micros = SystemClock.uptimeMillis() * 1000
        val moved = s.client.all(RelativePointer::class.java)
        moved.forEach { it.motion(micros, dx, dy) }
        if (moved.isNotEmpty()) pointersOf(s.client).forEach { it.frame() }
    }

    private var lastX = 0f
    private var lastY = 0f

    private fun pointersOf(client: Client) = client.all(PointerResource::class.java)

    fun setKeyboardFocus(surface: Surface?) {
        if (surface === keyboardFocus || surface?.destroyed == true) return
        // Android doesn't tell a window about keys released after it lost focus.
        pressedKeys.clear()
        depressedMods = 0
        keyboardFocus?.let { old ->
            textInputsOf(old.client).forEach { it.leave(old) }
            keyboardsOf(old.client).forEach { it.send(it.event(2).uint(server.nextSerial()).obj(old.id)) }
        }
        val previous = keyboardFocus
        keyboardFocus = surface
        surface?.let { s ->
            if (s.client !== previous?.client) {
                server.selection.focusChanged(s.client)
                server.primary.offer(s.client)
            }
            keyboardsOf(s.client).forEach {
                it.send(it.event(1).uint(server.nextSerial()).obj(s.id).ints(IntArray(0)))
                sendModifiers(it)
            }
            // foot expects the keyboard's enter first.
            textInputsOf(s.client).forEach { it.enter(s) }
        }
        applyHolds()
    }

    fun key(
        code: Int,
        pressed: Boolean,
    ) {
        if (pressed && !pressedKeys.add(code)) return
        if (!pressed && !pressedKeys.remove(code)) return
        val focus = keyboardFocus ?: return
        val serial = server.nextSerial()
        val time = now()
        keyboardsOf(focus.client).forEach {
            it.send(it.event(3).uint(serial).uint(time).uint(code).uint(if (pressed) 1 else 0))
        }
        val bit = modifierBit(code)
        if (bit != 0) {
            if (bit == MOD_LOCK) {
                if (pressed) lockedMods = lockedMods xor MOD_LOCK
            } else {
                depressedMods = pressedKeys.fold(0) { acc, k -> acc or (modifierBit(k).takeIf { it != MOD_LOCK } ?: 0) }
            }
            keyboardsOf(focus.client).forEach(::sendModifiers)
        }
    }

    private fun sendModifiers(k: KeyboardResource) {
        k.send(k.event(4).uint(server.nextSerial()).uint(depressedMods).uint(0).uint(lockedMods).uint(group))
    }


    fun pointerMotion(
        surface: Surface?,
        x: Float,
        y: Float,
    ) {
        if (surface?.destroyed == true) return pointerMotion(null, 0f, 0f)
        drag?.let { return it.motion(surface, x, y) }
        val dx = x - lastX
        val dy = y - lastY
        lastX = x
        lastY = y
        if (surface !== pointerFocus) {
            pointerFocus?.let { old ->
                pointersOf(old.client).forEach {
                    it.send(it.event(1).uint(server.nextSerial()).obj(old.id))
                    it.frame()
                }
            }
            pointerFocus = surface
            surface?.let { s ->
                pointersOf(s.client).forEach {
                    it.send(it.event(0).uint(server.nextSerial()).obj(s.id).fixed(x).fixed(y))
                    it.frame()
                }
            }
            if (surface == null) showCursor(Cursor.Default)
            applyHolds()
            return
        }
        val s = surface ?: return
        if (locked) return
        val time = now()
        if (s.client.all(RelativePointer::class.java).isNotEmpty()) relativeMotion(dx, dy)
        pointersOf(s.client).forEach {
            it.send(it.event(2).uint(time).fixed(x).fixed(y))
            it.frame()
        }
    }

    fun pointerButton(
        button: Int,
        pressed: Boolean,
    ) {
        buttonsDown = (buttonsDown + if (pressed) 1 else -1).coerceAtLeast(0)
        drag?.let {
            if (pressed) return
            it.drop()
            return endDrag()
        }
        val s = pointerFocus ?: return
        val serial = server.nextSerial()
        val time = now()
        pointersOf(s.client).forEach {
            it.send(it.event(3).uint(serial).uint(time).uint(button).uint(if (pressed) 1 else 0))
            it.frame()
        }
    }

    fun pointerAxis(
        dx: Float,
        dy: Float,
        source: Int,
        steps: Int = 0,
    ) {
        val s = pointerFocus ?: return
        val time = now()
        pointersOf(s.client).forEach { p ->
            if (p.version >= 5) p.send(p.event(6).uint(source))
            if (dy != 0f) {
                if (p.version >= 5 && steps != 0) p.send(p.event(8).uint(0).int(steps))
                p.send(p.event(4).uint(time).uint(0).fixed(dy))
            }
            if (dx != 0f) p.send(p.event(4).uint(time).uint(1).fixed(dx))
            p.frame()
        }
    }

    fun pointerAxisStop() {
        val s = pointerFocus ?: return
        val time = now()
        pointersOf(s.client).filter { it.version >= 5 }.forEach { p ->
            p.send(p.event(7).uint(time).uint(0))
            p.frame()
        }
    }

    private val touchFocus = HashMap<Int, Surface>()

    private fun touchesOf(client: Client) = client.all(TouchResource::class.java)

    fun wantsTouch(surface: Surface) = touchesOf(surface.client).isNotEmpty()

    fun touchDown(
        surface: Surface,
        id: Int,
        x: Float,
        y: Float,
    ) {
        if (surface.destroyed) return
        touchFocus[id] = surface
        val serial = server.nextSerial()
        val time = now()
        touchesOf(surface.client).forEach {
            it.send(it.event(0).uint(serial).uint(time).obj(surface.id).int(id).fixed(x).fixed(y))
            it.send(it.event(3))
        }
    }

    fun touchMotion(
        id: Int,
        x: Float,
        y: Float,
    ) {
        val surface = touchFocus[id] ?: return
        val time = now()
        touchesOf(surface.client).forEach {
            it.send(it.event(2).uint(time).int(id).fixed(x).fixed(y))
            it.send(it.event(3))
        }
    }

    fun touchUp(id: Int) {
        val surface = touchFocus.remove(id) ?: return
        val serial = server.nextSerial()
        val time = now()
        touchesOf(surface.client).forEach {
            it.send(it.event(1).uint(serial).uint(time).int(id))
            it.send(it.event(3))
        }
    }

    fun surfaceDestroyed(surface: Surface) {
        if (pointerFocus === surface) {
            pointerFocus = null
            showCursor(Cursor.Default)
        }
        drag?.surfaceDestroyed(surface)
        holds.filter { it.surface === surface }.forEach(::removeHold)
        if ((cursor as? Cursor.Picture)?.surface === surface) showCursor(Cursor.Default)
        if (keyboardFocus === surface) keyboardFocus = null
        touchFocus.values.removeAll { it === surface }
    }
}

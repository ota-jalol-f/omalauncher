package dev.omalauncher.ui.desk

import android.graphics.Rect
import dev.omalauncher.widgets.lang.Lst
import dev.omalauncher.widgets.lang.Null
import dev.omalauncher.widgets.lang.Num
import dev.omalauncher.widgets.lang.Obj
import dev.omalauncher.widgets.lang.Str
import dev.omalauncher.widgets.lang.Value
import dev.omalauncher.widgets.lang.bool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class DeskAgent(
    private val host: DeskHost,
) {
    private val prefs get() = host.prefs

    suspend fun run(args: List<String>): Result<Value> =
        runCatching {
            val verb = args.firstOrNull().orEmpty()
            val rest = args.drop(1)
            when (verb) {
                "", "state" -> Unit
                "apps" -> return@runCatching Lst(host.apps.all().map { Obj(mapOf("key" to Str(it.key), "name" to Str(it.label), "kind" to Str(it.kind.name.lowercase()))) })
                "open" -> open(rest.joinToString(" "))
                "window" -> window(rest)
                "dock" -> dock(rest)
                "wallpaper" -> wallpaper(rest.joinToString(" "))
                "widgets" -> {
                    prefs.widgets = onOff(rest.firstOrNull())
                    host.screen?.resizeDesk()
                }
                "widget" -> {
                    val name = rest.dropLast(1).joinToString(" ")
                    val item = DeskWidgets.onHome(host.runtime.widgets).firstOrNull { it.spec.name.equals(name, ignoreCase = true) || it.key == name } ?: fail("no widget $name on the home screen")
                    prefs.hiddenWidgets = if (onOff(rest.lastOrNull())) prefs.hiddenWidgets - item.key else prefs.hiddenWidgets + item.key
                    host.screen?.resizeDesk()
                }
                "size" -> {
                    prefs.uiScale = percent(rest, DeskPrefs.DESK_SIZES)
                    host.screen?.resizeDesk()
                }
                "window-size" -> {
                    prefs.windowScale = percent(rest, DeskPrefs.WINDOW_SIZES)
                    host.screen?.rescaleWindows()
                }
                "language" -> {
                    val tag = rest.firstOrNull() ?: fail("language <${DESK_LANGUAGES.joinToString("|")}|phone>")
                    prefs.language = if (tag == "phone") "" else DESK_LANGUAGES.firstOrNull { it.equals(tag, ignoreCase = true) } ?: fail("no language $tag")
                    host.runtime.followLanguage()
                    host.screen?.relanguage()
                }
                else -> fail("unknown command $verb")
            }
            state()
        }

    private fun state(): Value {
        val s = host.screen
        val monitor = host.monitor()
        return Obj(
            mapOf(
                "monitor" to (if (s == null || monitor == null) Null else Obj(mapOf("name" to Str(monitor.name), "width" to Num(s.root.width.toDouble()), "height" to Num(s.root.height.toDouble())))),
                "language" to Str(prefs.language.ifEmpty { "phone" }),
                "size" to Num(prefs.uiScale.toDouble()),
                "windowSize" to Num(prefs.windowScale.toDouble()),
                "wallpaper" to Str(prefs.wallpaper),
                "widgets" to bool(prefs.widgets),
                "widgetList" to Lst(DeskWidgets.onHome(host.runtime.widgets).map { Obj(mapOf("name" to Str(it.spec.name), "shown" to bool(it.key !in prefs.hiddenWidgets))) }),
                "dock" to Obj(mapOf("side" to Str(prefs.dockSide), "size" to Num(prefs.dockSize.toDouble()), "autohide" to bool(prefs.dockAutoHide), "pinned" to Lst(prefs.pinned.map(::Str)))),
                "windows" to Lst(s?.windows.orEmpty().map { w -> windowOf(s!!, w) }),
            ),
        )
    }

    private fun windowOf(
        s: DeskScreen,
        w: DeskWindow,
    ): Value {
        val b = w.placedBounds()
        return Obj(
            mapOf(
                "id" to Num(w.number.toDouble()),
                "app" to Str(w.content.appKey),
                "title" to Str(w.title.text.toString()),
                "x" to Num(b.left.toDouble()),
                "y" to Num(b.top.toDouble()),
                "width" to Num(b.width().toDouble()),
                "height" to Num(b.height().toDouble()),
                "focused" to bool(s.top() === w),
                "minimized" to bool(w.minimized),
                "maximized" to bool(w.maximized),
                "fullscreen" to bool(w.fullscreen),
            ),
        )
    }

    private fun desk() = host.screen ?: fail("no monitor connected")

    private fun open(name: String) {
        val s = desk()
        val app = host.apps.find(name) ?: host.apps.all().firstOrNull { it.label.equals(name, ignoreCase = true) } ?: fail("no app $name; see `desk apps`")
        s.launch(app)
    }

    private fun window(args: List<String>) {
        val s = desk()
        val id = args.firstOrNull()?.toIntOrNull() ?: fail("window <id> focus|close|minimize|maximize|fullscreen|move <x> <y>|size <width> <height>")
        val w = s.windows.firstOrNull { it.number == id } ?: fail("no window $id")
        val n = args.drop(2).map { it.toIntOrNull() ?: fail("not a number: $it") }
        val usage = "window <id> focus|close|minimize|maximize|fullscreen|move <x> <y>|size <width> <height>"
        if (args.getOrNull(1) in listOf("move", "size") && n.size != 2) fail(usage)
        when (args.getOrNull(1)) {
            "focus" -> {
                if (w.minimized) w.restoreFromDock()
                s.focus(w)
            }
            "close" -> w.close()
            "minimize" -> w.minimize()
            "maximize" -> w.toggleMaximize()
            "fullscreen" -> w.toggleFullscreen()
            "move" -> {
                val b = w.placedBounds()
                val work = s.workArea()
                val x = n[0].coerceIn(work.left - b.width() + MIN_VISIBLE, work.right - MIN_VISIBLE)
                val y = n[1].coerceIn(work.top, work.bottom - MIN_VISIBLE)
                w.place(framed(w, Rect(x, y, x + b.width(), y + b.height())))
            }
            "size" -> {
                val b = w.placedBounds()
                val work = s.workArea()
                val width = n[0].coerceIn(s.style.dp(MIN_WIDTH_DP), work.width())
                val height = n[1].coerceIn(s.style.dp(MIN_HEIGHT_DP), work.height())
                w.place(framed(w, Rect(b.left, b.top, b.left + width, b.top + height)))
            }
            else -> fail(usage)
        }
    }

    private fun framed(
        w: DeskWindow,
        r: Rect,
    ) = Rect(r.left - w.border, r.top - w.border, r.right + w.border, r.bottom + w.border)

    private fun dock(args: List<String>) {
        val value = args.getOrNull(1)
        when (args.firstOrNull()) {
            "side" -> prefs.dockSide = value?.takeIf { it in listOf(DeskPrefs.SIDE_LEFT, DeskPrefs.SIDE_BOTTOM, DeskPrefs.SIDE_RIGHT) } ?: fail("dock side left|bottom|right")
            "size" -> prefs.dockSize = percent(args.drop(1), DeskPrefs.DOCK_SIZES)
            "hide" -> prefs.dockAutoHide = onOff(value)
            "pin" -> {
                val app = host.apps.find(value.orEmpty()) ?: fail("no app $value; see `desk apps`")
                if (app.key !in prefs.pinned) prefs.pinned = prefs.pinned + app.key
            }
            "unpin" -> prefs.pinned = prefs.pinned - value.orEmpty()
            else -> fail("dock side|size|hide|pin|unpin")
        }
        host.screen?.rebuildChrome()
    }

    private suspend fun wallpaper(value: String) {
        when {
            value == "theme" -> prefs.wallpaper = DeskPrefs.WALLPAPER_THEME
            value in DeskWallpapers.GRADIENTS -> prefs.wallpaper = value
            value.matches(Regex("#[0-9a-fA-F]{6}")) -> prefs.wallpaper = value.lowercase()
            value.startsWith("/") || value.startsWith("~") -> {
                val file = host.runtime.proot.guestFile(value.replaceFirst(Regex("^~"), host.runtime.proot.account.home))
                if (file == null || !file.isFile || !withContext(Dispatchers.IO) { host.wallpapers.keep(file) }) fail("can't use $value as a picture")
            }
            else -> fail("wallpaper <picture file>|theme|${DeskWallpapers.GRADIENTS.keys.joinToString("|")}|#rrggbb")
        }
        host.screen?.loadWallpaper()
    }

    private fun percent(
        args: List<String>,
        allowed: IntRange,
    ): Int {
        val n = args.firstOrNull()?.removeSuffix("%")?.toIntOrNull() ?: fail("a percentage, ${allowed.first} to ${allowed.last}")
        if (n !in allowed) fail("${allowed.first} to ${allowed.last}")
        return n
    }

    private fun onOff(value: String?) =
        when (value) {
            "on" -> true
            "off" -> false
            else -> fail("on or off")
        }

    private fun fail(message: String): Nothing = throw IllegalArgumentException(message)

    private companion object {
        const val MIN_VISIBLE = 80
        const val MIN_WIDTH_DP = 360
        const val MIN_HEIGHT_DP = 240
    }
}

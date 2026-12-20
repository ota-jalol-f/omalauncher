package dev.omalauncher.ui.desk

import android.content.Context
import androidx.core.content.edit

class DeskPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("desk", Context.MODE_PRIVATE)

    var dockSide: String
        get() = prefs.getString("dock_side", SIDE_RIGHT) ?: SIDE_RIGHT
        set(value) = prefs.edit { putString("dock_side", value) }

    var dockAutoHide: Boolean
        get() = prefs.getBoolean("dock_hide", true)
        set(value) = prefs.edit { putBoolean("dock_hide", value) }

    var dockSize: Int
        get() = prefs.getInt("dock_size", 100).coerceIn(DOCK_SIZES)
        set(value) = prefs.edit { putInt("dock_size", value) }

    var pinned: List<String>
        get() = prefs.getString("pinned", null)?.split('\n')?.filter { it.isNotEmpty() } ?: DEFAULT_PINNED
        set(value) = prefs.edit { putString("pinned", value.joinToString("\n")) }

    var pointerSpeed: Float
        get() = prefs.getFloat("pointer_speed", 1f)
        set(value) = prefs.edit { putFloat("pointer_speed", value) }

    var naturalScroll: Boolean
        get() = prefs.getBoolean("natural_scroll", true)
        set(value) = prefs.edit { putBoolean("natural_scroll", value) }

    var phoneScreen: String
        get() = prefs.getString("phone_screen", PHONE_KEEP) ?: PHONE_KEEP
        set(value) = prefs.edit { putString("phone_screen", value) }

    var powerKey: String
        get() = prefs.getString("power_key", POWER_SCREEN) ?: POWER_SCREEN
        set(value) = prefs.edit { putString("power_key", value) }

    var powerHeld: Boolean
        get() = prefs.getBoolean("power_held", false)
        set(value) = prefs.edit(commit = true) { putBoolean("power_held", value) }

    var powerBefore: String?
        get() = prefs.getString("power_before", null)
        set(value) = prefs.edit(commit = true) { putString("power_before", value) }

    var widgets: Boolean
        get() = prefs.getBoolean("widgets", true)
        set(value) = prefs.edit { putBoolean("widgets", value) }

    var hiddenWidgets: Set<String>
        get() = prefs.getStringSet("hidden_widgets", null).orEmpty()
        set(value) = prefs.edit { putStringSet("hidden_widgets", value) }

    var language: String
        get() = prefs.getString("language", "") ?: ""
        set(value) = prefs.edit { putString("language", value) }

    var microphone: String
        get() = prefs.getString("microphone", "") ?: ""
        set(value) = prefs.edit { putString("microphone", value) }

    var shotCopies: Boolean
        get() = prefs.getBoolean("shot_copies", true)
        set(value) = prefs.edit { putBoolean("shot_copies", value) }

    var shotCard: Boolean
        get() = prefs.getBoolean("shot_card", true)
        set(value) = prefs.edit { putBoolean("shot_card", value) }

    var noScreensaver: Boolean
        get() = prefs.getBoolean("no_screensaver", true)
        set(value) = prefs.edit { putBoolean("no_screensaver", value) }

    var savedScreensaver: String?
        get() = prefs.getString("saved_screensaver", null)
        set(value) = prefs.edit { putString("saved_screensaver", value) }

    var wallpaper: String
        get() = prefs.getString("wallpaper", WALLPAPER_THEME) ?: WALLPAPER_THEME
        set(value) = prefs.edit { putString("wallpaper", value) }

    var uiScale: Int
        get() = prefs.getInt("ui_scale", 100)
        set(value) = prefs.edit { putInt("ui_scale", value) }

    var windowScale: Int
        get() = prefs.getInt("window_scale", 100)
        set(value) = prefs.edit { putInt("window_scale", value) }

    var monitorMode: String?
        get() = prefs.getString("monitor_mode", null)
        set(value) = prefs.edit { putString("monitor_mode", value) }

    var openOnConnect: Boolean
        get() = prefs.getBoolean("open_on_connect", true)
        set(value) = prefs.edit { putBoolean("open_on_connect", value) }

    var padSideways: Boolean
        get() = prefs.getBoolean("pad_sideways", false)
        set(value) = prefs.edit { putBoolean("pad_sideways", value) }

    fun hasOwnScale(app: String) = prefs.contains("scale.$app")

    fun scaleOf(app: String) = prefs.getInt("scale.$app", windowScale)

    fun setScaleOf(
        app: String,
        percent: Int,
    ) = prefs.edit { putInt("scale.$app", percent) }

    companion object {
        const val SIDE_RIGHT = "right"
        const val SIDE_BOTTOM = "bottom"
        const val SIDE_LEFT = "left"
        const val PHONE_KEEP = "keep"
        const val PHONE_DIM = "dim"
        const val PHONE_OFF = "off"
        const val POWER_SCREEN = "screen"
        const val POWER_USUAL = "usual"
        const val WALLPAPER_THEME = "theme"
        const val WALLPAPER_FILE = "file"
        const val WALLPAPER_BACKGROUND = "bg:"
        const val SCALE_STEP = 5
        val DOCK_SIZES = 50..150
        val POINTER_SPEEDS = 30..300
        val DESK_SIZES = 70..150
        val WINDOW_SIZES = 50..150
        val DEFAULT_PINNED = listOf("b:files", "b:terminal", "a:com.android.chrome", "a:com.google.android.youtube", "a:org.telegram.messenger", "b:settings")
    }
}

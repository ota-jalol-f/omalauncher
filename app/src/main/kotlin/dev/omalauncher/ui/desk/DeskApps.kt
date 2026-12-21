package dev.omalauncher.ui.desk

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.asAndroidBitmap
import dev.omalauncher.R
import dev.omalauncher.Runtime
import dev.omalauncher.ui.desk.chrome.AppTile
import dev.omalauncher.ui.desk.chrome.Glyph
import dev.omalauncher.linux.LinuxApp

class DeskApp(
    val key: String,
    val label: String,
    val icon: Drawable,
    val kind: Kind,
    val component: ComponentName? = null,
    val linux: LinuxApp? = null,
    val portrait: Boolean = false,
) {
    enum class Kind { ANDROID, LINUX, BUILT_IN }

    val pkg get() = component?.packageName ?: key
    val fromLinux get() = kind == Kind.LINUX || key == DeskApps.TERMINAL
}

class DeskApps(
    private val context: Context,
    private val runtime: Runtime,
    private val strings: DeskStrings,
) {
    private var android: List<DeskApp> = emptyList()
    private val icons = HashMap<String, Drawable>()

    fun refresh() {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        android =
            pm.queryIntentActivities(intent, 0)
                .filter { it.activityInfo.packageName != context.packageName }
                .map { r ->
                    val c = ComponentName(r.activityInfo.packageName, r.activityInfo.name)
                    val o = r.activityInfo.screenOrientation
                    DeskApp(
                        "a:${c.packageName}",
                        r.loadLabel(pm).toString(),
                        icons.getOrPut(c.flattenToShortString()) { r.loadIcon(pm) },
                        DeskApp.Kind.ANDROID,
                        component = c,
                        portrait = o in PORTRAIT,
                    )
                }
    }

    fun builtIns(): List<DeskApp> =
        buildList {
            add(DeskApp(FILES, strings.get(R.string.desk_files), AppTile(Glyph(Glyph.Kind.FOLDER, 0xFFFFFFFF.toInt(), 1.8f), 0xFF3D8BFD.toInt()), DeskApp.Kind.BUILT_IN))
            if (runtime.linuxReady) add(DeskApp(TERMINAL, strings.get(R.string.desk_terminal), AppTile(Glyph(Glyph.Kind.TERMINAL, 0xFFFFFFFF.toInt(), 1.8f), 0xFF2B2D35.toInt()), DeskApp.Kind.BUILT_IN))
            add(DeskApp(SETTINGS, strings.get(R.string.desk_settings), AppTile(Glyph(Glyph.Kind.GEAR, 0xFFFFFFFF.toInt(), 1.8f), 0xFF6E6E78.toInt()), DeskApp.Kind.BUILT_IN))
        }

    fun linux(): List<DeskApp> =
        if (!runtime.linuxReady) {
            emptyList()
        } else {
            runtime.linuxApps.apps.filter { !it.terminal || it.exec.isNotEmpty() }.map { app ->
                val bitmap = runtime.linuxApps.icons[app.id]?.asAndroidBitmap()
                DeskApp(
                    "l:${app.id}",
                    app.name,
                    bitmap?.let { BitmapDrawable(context.resources, it) } ?: Glyph(Glyph.Kind.TERMINAL, 0xFFDDDDDD.toInt()),
                    DeskApp.Kind.LINUX,
                    linux = app,
                )
            }
        }

    fun all(): List<DeskApp> = (builtIns() + android + linux()).sortedBy { it.label.lowercase() }

    fun find(key: String): DeskApp? = builtIns().firstOrNull { it.key == key } ?: android.firstOrNull { it.key == key || it.component?.flattenToString() == key.removePrefix("a:") } ?: linux().firstOrNull { it.key == key }

    fun androidIcon(pkg: String): Drawable? = android.firstOrNull { it.pkg == pkg }?.icon

    companion object {
        const val FILES = "b:files"
        const val TERMINAL = "b:terminal"
        const val SETTINGS = "b:settings"
        private val PORTRAIT =
            setOf(
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
                ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT,
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
            )
    }
}

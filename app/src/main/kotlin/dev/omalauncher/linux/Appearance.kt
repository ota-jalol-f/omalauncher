package dev.omalauncher.linux

import android.content.res.Configuration
import android.content.res.Resources
import androidx.annotation.WorkerThread
import java.io.File

class Appearance(
    private val proot: Proot,
) {
    @WorkerThread
    @Synchronized
    fun apply() {
        if (!File(proot.rootfs, SCHEMA).isFile) return
        runCatching { proot.run(appearanceScript(androidIsDark())) }
    }

    companion object {
        private const val SCHEMA = "usr/share/glib-2.0/schemas/org.gnome.desktop.interface.gschema.xml"

        fun androidIsDark() = Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }
}

internal fun appearanceScript(dark: Boolean): String {
    val scheme = if (dark) "prefer-dark" else "prefer-light"
    val theme = if (dark) "Adwaita-dark" else "Adwaita"
    return "${SessionBus.AFTER_BUS} for s in 'color-scheme $scheme' 'gtk-theme $theme'; do gsettings set org.gnome.desktop.interface \$s; done"
}

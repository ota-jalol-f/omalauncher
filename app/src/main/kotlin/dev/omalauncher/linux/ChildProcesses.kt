package dev.omalauncher.linux

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.util.Log

object ChildProcesses {
    const val SETTING = "settings_enable_monitor_phantom_procs"
    const val UNLIMITED = "false"

    fun limited(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && Settings.Global.getString(context.contentResolver, SETTING) != UNLIMITED

    fun unlimit(context: Context): Boolean {
        if (!limited(context)) return true
        if (context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) != PackageManager.PERMISSION_GRANTED) return false
        return runCatching { Settings.Global.putString(context.contentResolver, SETTING, UNLIMITED) }
            .onFailure { Log.w("child-processes", "still limited to 32", it) }
            .getOrDefault(false)
    }
}

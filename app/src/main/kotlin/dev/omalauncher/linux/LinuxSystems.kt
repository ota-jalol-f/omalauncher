package dev.omalauncher.linux

import android.content.Context
import androidx.core.content.edit
import dev.omalauncher.storage.LauncherData

object LinuxSystems {
    const val MAIN = "arch"
    const val OMARCHY = "omarchy"
    private const val KEY = "linux_system"

    val all = listOf(MAIN, OMARCHY)

    fun dir(system: String) = if (system == MAIN) MAIN else "system-$system"

    fun current(context: Context): String = LauncherData.prefs(context).getString(KEY, MAIN)?.takeIf { it in all } ?: MAIN

    fun choose(
        context: Context,
        system: String,
    ) = LauncherData.prefs(context).edit(commit = true) { putString(KEY, system) }
}

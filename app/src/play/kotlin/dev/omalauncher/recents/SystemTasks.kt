package dev.omalauncher.recents

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle

private object NoSystemTasks : TaskSource {
    override val access = TasksAccess.Unsupported

    override fun refreshAccess() = Unit

    override fun requestPermission() = Unit

    override fun tasks(limit: Int) = emptyList<RecentTask>()

    override fun snapshot(taskId: Int): Bitmap? = null

    override fun open(
        taskId: Int,
        options: Bundle?,
    ) = false

    override fun remove(taskId: Int) = false

    override fun openAlone(taskId: Int) = false

    override fun windowModes() = emptySet<WindowMode>()

    override fun float(
        taskId: Int,
        bounds: Rect,
    ) = false

    override fun split(
        first: RecentTask,
        second: RecentTask,
    ) = false
}

fun taskSource(context: Context): TaskSource = NoSystemTasks

fun shizukuApp(context: Context): ComponentName? = null

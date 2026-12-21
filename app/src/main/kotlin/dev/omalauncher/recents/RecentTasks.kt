package dev.omalauncher.recents

import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import androidx.annotation.WorkerThread

/** Android's task, as the system's own recents screen lists it. */
data class RecentTask(
    val id: Int,
    val packageName: String,
    val className: String,
    val label: String?,
    /** Android's user id: 0 for the owner, another for a work profile or a clone. */
    val userId: Int,
    val home: Boolean,
    val baseIntent: Intent? = null,
    /** Android's uptime when the task last left the screen; a split pair leaves it together. */
    val lastActive: Long = 0L,
) {
    val component get() = ComponentName(packageName, className)
}

enum class WindowMode { Split, Float }

sealed interface TasksAccess {
    /** Play's build has no Shizuku client. */
    data object Unsupported : TasksAccess

    data object NotInstalled : TasksAccess

    data object NotRunning : TasksAccess

    data object NeedsPermission : TasksAccess

    data object Ready : TasksAccess

    data class Failed(
        val reason: String,
    ) : TasksAccess
}

interface TaskSource {
    val access: TasksAccess

    fun refreshAccess()

    fun requestPermission()

    @WorkerThread
    fun tasks(limit: Int): List<RecentTask>

    @WorkerThread
    fun snapshot(taskId: Int): Bitmap?

    @WorkerThread
    fun open(
        taskId: Int,
        options: Bundle?,
    ): Boolean

    @WorkerThread
    fun remove(taskId: Int): Boolean

    @WorkerThread
    fun openAlone(taskId: Int): Boolean

    @WorkerThread
    fun windowModes(): Set<WindowMode>

    @WorkerThread
    fun float(
        taskId: Int,
        bounds: Rect,
    ): Boolean

    @WorkerThread
    fun split(
        first: RecentTask,
        second: RecentTask,
    ): Boolean
}

fun shownTasks(
    tasks: List<RecentTask>,
    ownPackage: String,
    hidden: Set<String>,
): List<RecentTask> =
    tasks
        .filter { task -> !task.home && !(task.packageName == ownPackage && task.className in hidden) }
        .distinctBy { it.id }

fun groupSplits(
    tasks: List<RecentTask>,
    pairs: Collection<Pair<Int, Int>>,
    apart: Collection<Pair<Int, Int>> = emptyList(),
): List<List<RecentTask>> {
    val groups = mutableListOf<List<RecentTask>>()
    var i = 0
    while (i < tasks.size) {
        val task = tasks[i]
        val next = tasks.getOrNull(i + 1)
        val made = next?.let { n -> pairs.firstOrNull { it == (task.id to n.id) || it == (n.id to task.id) } }
        val separated = next != null && ((task.id to next.id) in apart || (next.id to task.id) in apart)
        val together = next != null && !separated && task.lastActive != 0L && task.lastActive == next.lastActive
        if (next != null && (made != null || together)) {
            groups += if (made != null && made.first == next.id) listOf(next, task) else listOf(task, next)
            i += 2
        } else {
            groups += listOf(task)
            i += 1
        }
    }
    return groups
}

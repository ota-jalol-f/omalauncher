package dev.omalauncher.recents

import org.junit.Assert.assertEquals
import org.junit.Test

class RecentTasksTest {
    private fun task(
        id: Int,
        pkg: String,
        cls: String = "$pkg.Main",
        home: Boolean = false,
        lastActive: Long = 0L,
    ) = RecentTask(id, pkg, cls, null, 0, home, lastActive = lastActive)

    @Test fun homeAppsAndTheRecentsScreenAreLeftOut() {
        val tasks =
            listOf(
                task(1, "org.mail"),
                task(2, "com.miui.home", home = true),
                task(3, "dev.omalauncher", "dev.omalauncher.RecentsActivity"),
                task(4, "dev.omalauncher", "dev.omalauncher.LinuxWindowActivity"),
                task(5, "org.maps"),
            )
        val shown = shownTasks(tasks, "dev.omalauncher", setOf("dev.omalauncher.RecentsActivity", "dev.omalauncher.MainActivity"))
        assertEquals(listOf(1, 4, 5), shown.map { it.id })
    }

    @Test fun eachTaskShowsOnce() {
        val shown = shownTasks(listOf(task(1, "org.mail"), task(1, "org.mail"), task(2, "org.mail")), "dev.omalauncher", emptySet())
        assertEquals(listOf(1, 2), shown.map { it.id })
    }

    @Test fun twoTasksThatLeftTheScreenTogetherAreOneSplit() {
        val tasks = listOf(task(1, "a", lastActive = 50), task(2, "b", lastActive = 40), task(3, "c", lastActive = 40), task(4, "d", lastActive = 10))
        assertEquals(listOf(listOf(1), listOf(2, 3), listOf(4)), groupSplits(tasks, emptyList()).map { group -> group.map { it.id } })
    }

    @Test fun aSplitTheLauncherMadeKeepsItsTopAppFirst() {
        val tasks = listOf(task(1, "a", lastActive = 50), task(2, "b", lastActive = 45))
        assertEquals(listOf(listOf(2, 1)), groupSplits(tasks, listOf(2 to 1)).map { group -> group.map { it.id } })
    }

    @Test fun tasksWithoutATimeAreNeverPaired() {
        val tasks = listOf(task(1, "a"), task(2, "b"))
        assertEquals(listOf(listOf(1), listOf(2)), groupSplits(tasks, emptyList()).map { group -> group.map { it.id } })
    }

    @Test fun aSeparatedPairShowsAsTwoCards() {
        val tasks = listOf(task(1, "a", lastActive = 40), task(2, "b", lastActive = 40))
        assertEquals(listOf(listOf(1), listOf(2)), groupSplits(tasks, emptyList(), listOf(2 to 1)).map { group -> group.map { it.id } })
    }
}

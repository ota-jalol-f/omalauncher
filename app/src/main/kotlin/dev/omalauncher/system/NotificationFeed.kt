package dev.omalauncher.system

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.graphics.drawable.Drawable
import android.service.notification.NotificationListenerService
import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.NotificationListenerService.RankingMap
import android.service.notification.StatusBarNotification
import java.util.concurrent.CopyOnWriteArraySet

class Note(
    val key: String,
    val app: String,
    val icon: Drawable?,
    val title: String,
    val text: String,
    val time: Long,
    val urgent: Boolean,
    val actions: List<Pair<String, () -> Unit>>,
    val open: (() -> Unit)?,
    val dismiss: () -> Unit,
)

object NotificationFeed {
    interface Listener {
        fun arrived(note: Note)

        fun changed()
    }

    private val notes = LinkedHashMap<String, Note>()
    private val listeners = CopyOnWriteArraySet<Listener>()

    val all: List<Note> get() = synchronized(notes) { notes.values.sortedByDescending { it.time } }

    fun listen(l: Listener) {
        listeners += l
    }

    fun forget(l: Listener) {
        listeners -= l
    }

    fun post(
        note: Note,
        alerts: Boolean = true,
    ) {
        synchronized(notes) { notes[note.key] = note }
        for (l in listeners) if (alerts) l.arrived(note) else l.changed()
    }

    fun remove(key: String) {
        if (synchronized(notes) { notes.remove(key) } != null) listeners.forEach { it.changed() }
    }

    fun clear() = all.forEach { it.dismiss() }

    fun connected(listener: NotificationListenerService) {
        val ranking = runCatching { listener.currentRanking }.getOrNull() ?: return
        runCatching { listener.activeNotifications }.getOrNull().orEmpty().forEach { posted(listener, it, ranking, alerts = false) }
    }

    fun posted(
        listener: NotificationListenerService,
        sbn: StatusBarNotification,
        ranking: RankingMap,
        alerts: Boolean = true,
    ) {
        if (sbn.packageName == listener.packageName || listeners.isEmpty()) return
        val n = sbn.notification
        val quiet = Notification.FLAG_ONGOING_EVENT or Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_FOREGROUND_SERVICE
        val rank = Ranking()
        val ranked = ranking.getRanking(sbn.key, rank)
        if (n.flags and quiet != 0 || (ranked && rank.importance < NotificationManager.IMPORTANCE_DEFAULT)) return remove(sbn.key)
        val note = runCatching { noteOf(listener, sbn) }.getOrNull() ?: return
        val again = synchronized(notes) { sbn.key in notes } && n.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0
        post(note, alerts && !again && rank.matchesInterruptionFilter())
    }

    private fun noteOf(
        listener: NotificationListenerService,
        sbn: StatusBarNotification,
    ): Note? {
        val n = sbn.notification
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: n.extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return null
        val pm = listener.packageManager
        val app = runCatching { pm.getApplicationInfo(sbn.packageName, 0) }.getOrNull()
        return Note(
            key = sbn.key,
            app = app?.let { pm.getApplicationLabel(it).toString() } ?: sbn.packageName,
            icon = n.getLargeIcon()?.loadDrawable(listener) ?: app?.let(pm::getApplicationIcon),
            title = title,
            text = text,
            time = sbn.postTime,
            urgent = false,
            actions = n.actions.orEmpty().filter { it.remoteInputs.isNullOrEmpty() }.map { a -> a.title.toString() to { runCatching { a.actionIntent.send() }; Unit } },
            open = n.contentIntent?.let { intent -> { runCatching { intent.send() }; if (n.flags and Notification.FLAG_AUTO_CANCEL != 0) listener.cancelNotification(sbn.key) } },
            dismiss = { runCatching { listener.cancelNotification(sbn.key) }; remove(sbn.key) },
        )
    }

    fun manager(context: Context): NotificationManager = context.getSystemService(NotificationManager::class.java)
}

package dev.omalauncher.assistant

import android.util.Log
import androidx.annotation.MainThread
import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

data class Line(
    val who: String,
    val text: String,
    val at: Long = System.currentTimeMillis(),
)

data class Conversation(
    val id: String,
    val title: String,
    val agent: String,
    val pinned: Boolean = false,
    val created: Long = System.currentTimeMillis(),
    val updated: Long = created,
    val sessions: Map<String, String> = emptyMap(),
    val first: String = "",
)

@MainThread
class Conversations(
    private val dir: File,
) {
    val all = mutableStateListOf<Conversation>()

    private val disk = Executors.newSingleThreadExecutor()

    private val index get() = File(dir, "conversations.json")

    private fun linesFile(id: String) = File(dir, "lines-$id.json")

    fun load() {
        all.clear()
        val arr =
            if (index.exists()) {
                runCatching { JSONArray(index.readText()) }.getOrElse {
                    Log.w("assistant", "the conversation list is unreadable; set aside, rebuilt from the conversations", it)
                    index.renameTo(File(dir, "conversations.unreadable-${System.currentTimeMillis()}.json"))
                    JSONArray()
                }
            } else {
                JSONArray()
            }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val sessions = o.optJSONObject("sessions")?.let { s -> s.keys().asSequence().associateWith { s.getString(it) } }.orEmpty()
            all += Conversation(o.getString("id"), o.optString("title"), o.optString("agent"), o.optBoolean("pinned"), o.optLong("created"), o.optLong("updated"), sessions, o.optString("first"))
        }
        val known = all.map { it.id }.toSet()
        val found =
            dir.listFiles().orEmpty()
                .mapNotNull { f -> Regex("lines-(.+)\\.json").matchEntire(f.name)?.groupValues?.get(1)?.takeIf { it !in known }?.let { it to f } }
                .mapNotNull { (id, f) ->
                    val first = lines(id).firstOrNull { it.who == "me" }?.text ?: return@mapNotNull null
                    Conversation(id, first.take(TITLE), "claude", created = f.lastModified(), updated = f.lastModified(), first = first.take(FIRST))
                }
        if (found.isNotEmpty()) {
            Log.i("assistant", "brought back ${found.size} conversations missing from the list")
            all += found
            all.sortByDescending { it.updated }
            save()
        }
    }

    fun get(id: String) = all.firstOrNull { it.id == id }

    fun create(agent: String): Conversation = Conversation(UUID.randomUUID().toString(), "", agent).also { all.add(0, it); save() }

    fun update(
        id: String,
        change: (Conversation) -> Conversation,
    ) {
        val i = all.indexOfFirst { it.id == id }
        if (i < 0) return
        all[i] = change(all[i])
        save()
    }

    fun touch(id: String) {
        val i = all.indexOfFirst { it.id == id }
        if (i < 0) return
        val c = all.removeAt(i).copy(updated = System.currentTimeMillis())
        all.add(0, c)
        save()
    }

    fun remove(id: String) {
        all.removeAll { it.id == id }
        save()
        val f = linesFile(id)
        disk.execute { f.delete() }
    }

    fun lines(id: String): List<Line> {
        val arr = runCatching { JSONArray(linesFile(id).readText()) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it).let { o -> Line(o.getString("who"), o.getString("text"), o.optLong("at")) } }
    }

    fun saveLines(
        id: String,
        lines: List<Line>,
    ) {
        val arr = JSONArray()
        for (l in lines) arr.put(JSONObject().put("who", l.who).put("text", l.text).put("at", l.at))
        val text = arr.toString()
        val f = linesFile(id)
        disk.execute { write(f, text) }
    }

    private fun save() {
        val arr = JSONArray()
        for (c in all) {
            val s = JSONObject()
            c.sessions.forEach { (k, v) -> s.put(k, v) }
            arr.put(
                JSONObject().put("id", c.id).put("title", c.title).put("agent", c.agent).put("pinned", c.pinned)
                    .put("created", c.created).put("updated", c.updated).put("sessions", s).put("first", c.first),
            )
        }
        val text = arr.toString()
        val f = index
        disk.execute { write(f, text) }
    }

    private fun write(
        f: File,
        text: String,
    ) {
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        }.onFailure { Log.w("assistant", "couldn't save ${f.name}", it) }
    }

    private companion object {
        const val TITLE = 40
        const val FIRST = 80
    }
}

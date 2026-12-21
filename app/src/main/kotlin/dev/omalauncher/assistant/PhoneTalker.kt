package dev.omalauncher.assistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import dev.omalauncher.R
import dev.omalauncher.linux.Proot
import dev.omalauncher.linux.shellQuote
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.util.concurrent.Executors

interface PhoneEvents {
    fun text(delta: String)

    fun done(error: String?)

    fun retract()
}

class Done(
    val forModel: String,
    val said: String? = null,
    val failed: Boolean = forModel.startsWith("error"),
)

internal class PhoneTalker(
    private val context: Context,
    private val proot: Proot,
    private val events: PhoneEvents,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "phone-talker").apply { isDaemon = true } }
    private val history = mutableListOf<JSONObject>()

    @Volatile private var closed = false

    val fresh: Boolean get() = !asked

    val busy: Boolean get() = turning || synchronized(pending) { pending.isNotEmpty() }

    @Volatile private var turning = false

    private var asked = false

    init {
        PhoneModel.acquire()
    }

    @MainThread
    fun ask(text: String) {
        asked = true
        synchronized(pending) { pending += text }
        worker.execute { next() }
    }

    private val pending = mutableListOf<String>()

    @WorkerThread
    private fun next() {
        val texts = synchronized(pending) { pending.toList().also { pending.clear() } }
        if (texts.isEmpty()) return
        turn(texts.joinToString("\n"))
    }

    @MainThread
    fun warm() {
        worker.execute { serverOrNull() }
    }

    @MainThread
    fun close() {
        if (closed) return
        closed = true
        worker.shutdown()
        PhoneModel.release()
    }

    @WorkerThread
    private fun serverOrNull(): PhoneModel.Server? = if (closed) null else PhoneModel.server(context)

    @WorkerThread
    private fun turn(text: String) {
        turning = true
        try {
            talk(text)
        } finally {
            turning = false
        }
    }

    @WorkerThread
    private fun finish(error: String?) {
        turning = false
        post { events.done(error) }
    }

    @WorkerThread
    private fun talk(text: String) {
        val s = serverOrNull() ?: return finish("phone model")
        val content = userText(text)
        said = Regex("""<said>([\s\S]*?)</said>""").findAll(text).joinToString("\n") { it.groupValues[1] }.lowercase()
        Log.i(TAG, "user: ${content.take(300).replace('\n', ' ')}")
        history += JSONObject().put("role", "user").put("content", content)
        trim()
        var error: String? = null
        var nudged = false
        var failed = false
        var answered = false
        for (round in 0 until ROUNDS) {
            val reply = runCatching { complete(s) }.getOrElse {
                Log.w(TAG, "the phone model failed", it)
                error = it.message ?: "phone model"
                null
            } ?: break
            Log.i(TAG, "round $round: ${reply.text.take(200).replace('\n', ' ')} ${reply.calls.joinToString { it.name + " " + it.args }}")
            val message = JSONObject().put("role", "assistant").put("content", reply.text)
            if (reply.calls.isEmpty()) {
                val claims = CLAIM.containsMatchIn(reply.text)
                if (claims && failed) {
                    val honest = context.getString(R.string.assistant_done_failed)
                    history += JSONObject().put("role", "assistant").put("content", honest)
                    post {
                        events.retract()
                        events.text(honest)
                    }
                    answered = true
                    break
                }
                history += message
                if (!nudged && "<said>" in text && claims) {
                    nudged = true
                    history += JSONObject().put("role", "user").put("content", NUDGE)
                    post { events.retract() }
                    continue
                }
                answered = true
                break
            }
            message.put("tool_calls", JSONArray(reply.calls.map { it.json }))
            history += message
            val results = reply.calls.map { c -> run(c).also { Log.i(TAG, "tool ${c.name} -> ${it.forModel.take(120).replace('\n', ' ')}") } }
            for ((c, r) in reply.calls.zip(results)) history += JSONObject().put("role", "tool").put("tool_call_id", c.id).put("content", r.forModel.take(TOOL_CHARS))
            failed = failed || results.any { it.failed }
            val spoken = results.mapNotNull { it.said }
            if (spoken.size == results.size) {
                val line = spoken.distinct().joinToString(" ")
                history += JSONObject().put("role", "assistant").put("content", line)
                post {
                    events.retract()
                    events.text(line)
                }
                Log.i(TAG, "said for the tools: $line")
                answered = true
                break
            }
        }
        if (!answered && error == null) {
            val honest = context.getString(R.string.assistant_done_failed)
            history += JSONObject().put("role", "assistant").put("content", honest)
            post { events.text(honest) }
        }
        finish(error)
        PhoneModel.saveOnce(s)
        if (used > PhoneModel.CONTEXT * COMPACT_AT) compact(s)
    }

    @Volatile private var used = 0

    private var said = ""

    @MainThread
    fun compactNow() {
        worker.execute { PhoneModel.server(context)?.let(::compact) }
    }

    val historySize get() = history.size

    @WorkerThread
    private fun compact(s: PhoneModel.Server) {
        var cut = history.size - KEEP_RECENT
        while (cut > 0 && history[cut].optString("role") != "user") cut--
        if (cut <= 0) return
        val old = history.subList(0, cut).joinToString("\n") { m -> m.optString("role") + ": " + m.optString("content").ifEmpty { m.optJSONArray("tool_calls")?.toString().orEmpty() } }
        val body =
            JSONObject()
                .put("messages", JSONArray().put(JSONObject().put("role", "system").put("content", SUMMARY)).put(JSONObject().put("role", "user").put("content", old)))
                .put("temperature", 0.2)
                .put("max_tokens", SUMMARY_TOKENS)
                .put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
        val summary =
            runCatching {
                val c = s.url("/v1/chat/completions").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.readTimeout = 120_000
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
                JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content").trim()
            }.getOrElse {
                Log.w(TAG, "couldn't summarize the conversation", it)
                return
            }
        if (summary.isEmpty()) return
        val rest = history.subList(cut, history.size).toList()
        history.clear()
        history += JSONObject().put("role", "user").put("content", "Summary of our conversation so far:\n$summary")
        history += JSONObject().put("role", "assistant").put("content", "OK.")
        history += rest
        Log.i(TAG, "compacted ${old.length} characters of the conversation into ${summary.length}, $used tokens were in use")
        used = 0
    }

    private fun userText(text: String): String {
        val parts = mutableListOf<String>()
        Regex("""<recent>([\s\S]*?)</recent>""").find(text)?.let { parts += "Earlier in this conversation:\n" + it.groupValues[1].trim() }
        val said = Regex("""<said>([\s\S]*?)</said>""").findAll(text).map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        if (said.isNotEmpty()) parts += said
        if (parts.isEmpty()) parts += text
        val now = java.text.SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", java.util.Locale.ENGLISH).format(java.util.Date())
        val notes = sh("ls -1 ~/notes 2>/dev/null | head -30").lines().filter { it.isNotBlank() && it != "(пусто)" }.joinToString(", ").ifEmpty { "none" }
        return "[Now: $now. Notes in ~/notes: $notes.]\n" + parts.joinToString("\n\n")
    }

    private fun trim() {
        while (history.size > 1 && history.sumOf { it.toString().length } > MAX_CHARS) history.removeAt(0)
        while (history.isNotEmpty() && history[0].optString("role") != "user") history.removeAt(0)
    }

    private class Call(
        val id: String,
        val name: String,
        val args: JSONObject,
        val json: JSONObject,
    )

    private class Reply(
        val text: String,
        val calls: List<Call>,
    )

    @WorkerThread
    private fun complete(s: PhoneModel.Server): Reply {
        val messages = JSONArray().put(JSONObject().put("role", "system").put("content", SYSTEM))
        history.forEach(messages::put)
        val body =
            JSONObject()
                .put("messages", messages)
                .put("tools", TOOLS)
                .put("stream", true)
                .put("temperature", 0.3)
                .put("cache_prompt", true)
                .put("chat_template_kwargs", JSONObject().put("enable_thinking", false))
        val c = s.url("/v1/chat/completions").openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.readTimeout = 120_000
        c.setRequestProperty("Content-Type", "application/json")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val text = StringBuilder()
        val names = sortedMapOf<Int, String>()
        val ids = sortedMapOf<Int, String>()
        val args = sortedMapOf<Int, StringBuilder>()
        c.inputStream.bufferedReader().use { r ->
            for (line in r.lineSequence()) {
                if (closed) break
                if (!line.startsWith("data: ")) continue
                val data = line.removePrefix("data: ").trim()
                if (data == "[DONE]") break
                val chunk = JSONObject(data)
                chunk.optJSONObject("timings")?.let { t -> used = t.optInt("cache_n") + t.optInt("prompt_n") + t.optInt("predicted_n") }
                val delta = chunk.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("delta") ?: continue
                delta.optString("content").takeIf { it.isNotEmpty() && !delta.isNull("content") }?.let { d ->
                    text.append(d)
                    post { events.text(d) }
                }
                val calls = delta.optJSONArray("tool_calls") ?: continue
                for (i in 0 until calls.length()) {
                    val t = calls.getJSONObject(i)
                    val k = t.optInt("index", i)
                    t.optString("id").takeIf { it.isNotEmpty() }?.let { ids[k] = it }
                    val f = t.optJSONObject("function") ?: continue
                    f.optString("name").takeIf { it.isNotEmpty() }?.let { names[k] = it }
                    args.getOrPut(k) { StringBuilder() }.append(f.optString("arguments"))
                }
            }
        }
        val calls =
            names.map { (k, name) ->
                val id = ids[k] ?: "call$k"
                val raw = args[k]?.toString().orEmpty()
                val json = JSONObject().put("id", id).put("type", "function").put("function", JSONObject().put("name", name).put("arguments", raw))
                Call(id, name, runCatching { JSONObject(raw) }.getOrDefault(JSONObject()), json)
            }
        return Reply(text.toString(), calls)
    }

    @WorkerThread
    private fun run(c: Call): Done {
        val a = c.args
        return when (c.name) {
            "read_file" -> {
                val out = sh("cat -- ${path(existing(notePath(a.optString("path"))))} 2>&1 | head -c 8000")
                if ("No such file" in out) Done("error: no such note; the notes are: " + sh("ls -1 ~/notes 2>/dev/null").lines().joinToString(", ")) else Done(out)
            }
            "list_files" -> Done(sh("ls -1 -- ${path(a.optString("folder").ifBlank { "~/notes" })}"))
            "write_file", "append_file" -> {
                var name = existing(notePath(a.optString("path")))
                if (NEW_NOTE.containsMatchIn(said) && name.startsWith("~/notes/") && stemOf(name).let { it.isNotEmpty() && it !in said.replace(Regex("[^\\p{L}\\p{N}]"), "") }) {
                    val slug = a.optString("content").lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 2 }.take(SLUG_WORDS).joinToString("_").ifEmpty { "note" }
                    val fresh = "~/notes/$slug.md"
                    if (sh("test -e ${path(fresh)} && echo yes").trim() != "yes") name = fresh
                }
                val replace = c.name == "write_file" && OVERWRITE.containsMatchIn(said)
                val exists = sh("test -e ${path(name)} && echo yes").trim() == "yes"
                val out = write(name, a.optString("content"), append = exists && !replace)
                if (out == "ok") Done("saved to $name", context.getString(R.string.assistant_done_note, name)) else Done(out)
            }
            else -> Done("error: no tool ${c.name}")
        }
    }

    private fun notePath(p: String) = p.trim().let { if ('/' in it || it.startsWith("~")) it else "~/notes/$it" }

    @WorkerThread
    private fun existing(name: String): String {
        if (!name.startsWith("~/notes/")) return name
        val stem = stemOf(name)
        if (stem.isEmpty()) return name
        val notes = sh("ls -1 ~/notes 2>/dev/null").lines().filter { it.isNotBlank() && it != "(пусто)" }
        if (notes.any { "~/notes/$it" == name }) return name
        val near = notes.filter { n -> stemOf(n).let { it.isNotEmpty() && (it in stem || stem in it || alike(it, stem)) } }
        return near.singleOrNull()?.let { "~/notes/$it" } ?: name
    }

    private fun alike(
        a: String,
        b: String,
    ): Boolean {
        val shared = a.zip(b).takeWhile { (x, y) -> x == y }.size
        return shared >= ALIKE_MIN && shared >= minOf(a.length, b.length) - ALIKE_ENDING
    }

    private fun stemOf(name: String) =
        name.substringAfterLast('/').substringBeforeLast('.').lowercase().replace(Regex("список|list|заметк[аи]|note|[^\\p{L}\\p{N}]"), "")

    private fun path(p: String): String {
        val t = p.trim().ifEmpty { "~/notes" }
        return if (t.startsWith("~/")) "\"\$HOME\"/" + shellQuote(t.removePrefix("~/")) else shellQuote(t)
    }

    @WorkerThread
    private fun write(
        p: String,
        content: String,
        append: Boolean,
    ): String {
        if (p.isBlank()) return "error: no path"
        val q = path(notePath(p))
        return runCatching {
            val proc = proot.process("mkdir -p \"\$(dirname $q)\" && cat ${if (append) ">>" else ">"} $q").redirectErrorStream(true).start()
            proc.outputStream.use { it.write((if (append) "\n" + content else content).toByteArray()) }
            val out = proc.inputStream.bufferedReader().readText()
            if (proc.waitFor() == 0) "ok" else "error: $out"
        }.getOrElse { "error: ${it.message}" }
    }

    @WorkerThread
    private fun sh(script: String): String =
        runCatching {
            val proc = proot.process(script).redirectErrorStream(true).start()
            proc.outputStream.close()
            val out = proc.inputStream.bufferedReader().readText()
            proc.waitFor()
            out.ifBlank { "(пусто)" }
        }.getOrElse { "error: ${it.message}" }

    private fun post(f: () -> Unit) {
        main.post { if (!closed) f() }
    }

    companion object {
        private const val TAG = "phone-talker"
        private const val ROUNDS = 4
        private val NEW_NOTE = Regex("(?iu)\\b(мысль|идею|идея|заметку|новую заметку|запомни|note|idea|thought)\\b")
        private const val SLUG_WORDS = 3
        private const val ALIKE_MIN = 4
        private const val ALIKE_ENDING = 2
        private val OVERWRITE = Regex("(?iu)перезапиш|замени|очисти|с нуля|overwrite|replace")
        private val CLAIM =
            Regex(
                "(?iu)\\b(включаю|включил[аи]?|выключаю|выключил[аи]?|увеличиваю|увеличил[аи]?|уменьшаю|уменьшил[аи]?|ставлю|поставил[аи]?|" +
                    "установил[аи]?|открываю|открыл[аи]?|записываю|записал[аи]?|отменяю|отменил[аи]?|передаю|передал[аи]?|" +
                    "поставлен[аоы]?|установлен[аоы]?|включ[её]н[аоы]?|выключен[аоы]?|отмен[её]н[аоы]?|сохран[её]н[аоы]?|записан[аоы]?|" +
                    "готово|сделано|done|turning|turned|set|opening|opened|saved|cancelled)\\b",
            )
        private const val NUDGE =
            "(You said you did something but called no tool, so nothing happened. Call the tool now, or tell the user you can't do it.)"
        private const val KEEP_RECENT = 8
        private const val COMPACT_AT = 0.6
        private const val SUMMARY_TOKENS = 400
        private const val SUMMARY =
            "Summarize this conversation between a user and their phone assistant for the assistant itself, so it can go on " +
                "without the full text: the user's facts and preferences, decisions, file names and their contents in short, " +
                "open questions. Write it in the user's language, as short notes, " +
                "under 150 words."
        private val MAX_CHARS = PhoneModel.CONTEXT * 3
        private const val TOOL_CHARS = 2_000

        internal const val SYSTEM =
            "You are the voice of a personal assistant on the user's phone and run on the phone itself, offline. The user " +
                "talks by voice, and speech recognition makes mistakes. Your replies are read aloud: answer in the user's " +
                "language in one or two short sentences, with no markdown, lists or emoji. Each user message starts with the current " +
                "date and time and the user's notes in square brackets: use them, for example when asked the time. " +
                "You chat and keep notes in ~/notes (read, write, add to them; a new thought or idea goes into a new note with a short " +
                "name of its own, unless the user names an existing note; open a note only when the user asks about notes). " +
                "The phone has no internet now; when it is back, a strong online agent answers instead of you. So anything that needs " +
                "the internet, current facts, research, code or many steps you can't do: say so in a few words and that it can be " +
                "asked again once the phone is online, or offer to write it down in a note; don't invent facts. You don't control the " +
                "phone: for alarms, timers, calls, messages, apps or settings say in a few words that the phone's own assistant " +
                "does that. Never say a thing is done unless a tool's result says so. When they just want to chat, discuss or get " +
                "advice, answer without tools. About yourself, if asked: you are Qwen3.5 4B running on the phone's own " +
                "chip, GPU when it can, with a 32 thousand token context; older parts of a long conversation get summarized."

        private fun tool(
            name: String,
            description: String,
            props: JSONObject,
            required: List<String>,
        ) = JSONObject().put("type", "function").put(
            "function",
            JSONObject().put("name", name).put("description", description)
                .put("parameters", JSONObject().put("type", "object").put("properties", props).put("required", JSONArray(required))),
        )

        private fun str(description: String? = null) = JSONObject().put("type", "string").apply { description?.let { put("description", it) } }

        internal val TOOLS =
            JSONArray()
                .put(tool("read_file", "Read a text file in the phone's Linux home.", JSONObject().put("path", str()), listOf("path")))
                .put(tool("write_file", "Create or overwrite a text file (Markdown is fine) in the phone's Linux home.", JSONObject().put("path", str()).put("content", str()), listOf("path", "content")))
                .put(tool("append_file", "Append text to the end of a file.", JSONObject().put("path", str()).put("content", str()), listOf("path", "content")))
                .put(tool("list_files", "List files in a folder of the phone's Linux home.", JSONObject().put("folder", str()), listOf("folder")))
    }
}

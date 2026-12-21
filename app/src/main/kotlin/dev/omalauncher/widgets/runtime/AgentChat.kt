package dev.omalauncher.widgets.runtime

import dev.omalauncher.linux.Proot
import dev.omalauncher.linux.killTree
import dev.omalauncher.linux.shellQuote
import dev.omalauncher.voice.AgentLink
import dev.omalauncher.voice.ClaudeLink
import dev.omalauncher.voice.CodexLink
import org.json.JSONObject
import dev.omalauncher.voice.json
import dev.omalauncher.widgets.lang.AGENTS
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import java.io.IOException

data class AgentSession(
    val id: String,
    val kept: Boolean,
    val forget: Boolean = false,
)

class AgentChat(
    private val proot: Proot,
) {
    fun open(
        agent: String,
        model: String?,
        system: String?,
        effort: String?,
        session: AgentSession?,
        input: ReceiveChannel<String>,
    ): Flow<String> {
        val command = command(agent, model, system, effort, session)
        return callbackFlow {
            val process = proot.process(command).start()
            launch(Dispatchers.IO) {
                try {
                    for (line in input) {
                        process.outputStream.write((line + "\n").toByteArray())
                        process.outputStream.flush()
                    }
                } catch (e: IOException) {
                    close(e)
                }
            }
            launch(Dispatchers.IO) {
                try {
                    process.inputStream.bufferedReader().useLines { lines -> lines.forEach { send(it) } }
                } catch (e: IOException) {
                }
                close()
            }
            awaitClose { killTree(process) }
        }.flowOn(Dispatchers.IO)
    }

    companion object {
        private val SENTENCE_END = Regex("""[.!?…]+["')\]»”]*(?=\s|$)|[。！？；]+[」』”）]*|\n+""")

        fun sentences(
            text: String,
            done: Boolean,
        ): List<String> {
            val out = ArrayList<String>()
            var from = 0
            for (m in SENTENCE_END.findAll(text)) {
                text.substring(from, m.range.last + 1).trim().takeIf { it.isNotEmpty() }?.let(out::add)
                from = m.range.last + 1
            }
            if (done) text.substring(from).trim().takeIf { it.isNotEmpty() }?.let(out::add)
            return out
        }

        fun claudeMessage(
            text: String,
            images: List<AgentImage>,
        ): String {
            val content = org.json.JSONArray()
            for (image in images) {
                content.put(json("type" to "image", "source" to json("type" to "base64", "media_type" to image.mediaType, "data" to image.base64)))
            }
            if (text.isNotEmpty() || images.isEmpty()) content.put(json("type" to "text", "text" to text))
            return json("type" to "user", "message" to json("role" to "user", "content" to content)).toString()
        }

        private val EFFORTS = listOf("low", "medium", "high", "xhigh", "max")

        private val MODEL = Regex("[A-Za-z0-9._\\-\\[\\]]{1,80}")

        private val SESSION_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        const val KEPT_DAYS = 30

        const val ONCE_MINUTES = 24 * 60

        private fun sessionStart(session: AgentSession): String {
            require(SESSION_ID.matches(session.id)) { "session id ${session.id} isn't a UUID" }
            val kind = if (session.kept) "kept" else "once"
            val id = session.id
            val home = "\"${'$'}HOME\""
            val projects = "$home/.claude/projects"
            val stale =
                "find $projects -path '*omalauncher-agents-once/*.jsonl' -mmin +$ONCE_MINUTES 2>/dev/null; " +
                    "find $projects -path '*omalauncher-agents-kept/*.jsonl' -mtime +$KEPT_DAYS 2>/dev/null" +
                    (if (session.forget) "; echo $projects/*omalauncher-agents-$kind/$id.jsonl" else "")
            return "mkdir -p $home/.cache/omalauncher/agents/$kind && cd $home/.cache/omalauncher/agents/$kind || exit 1; " +
                "for f in ${'$'}($stale); do s=${'$'}(basename \"${'$'}f\" .jsonl); " +
                "[ -n \"${'$'}s\" ] && rm -rf \"${'$'}f\" $home/.claude/*/\"${'$'}s\"* $projects/*/\"${'$'}s\"*; done; " +
                "set -- $projects/*omalauncher-agents-$kind/$id.jsonl; " +
                "if [ -e \"${'$'}1\" ]; then S='--resume $id'; else S='--session-id $id'; fi; "
        }

        fun link(
            agent: String,
            model: String?,
            system: String?,
            write: (String) -> Unit,
        ): AgentLink =
            when (agent) {
                "codex" -> {
                    val thread =
                        json("approvalPolicy" to "never", "sandbox" to "read-only", "ephemeral" to true)
                            .apply { model?.let { put("model", it) } }
                            .apply { system?.takeIf { it.isNotBlank() }?.let { put("baseInstructions", it) } }
                    CodexLink(withThread(thread, write), Proot.GUEST_HOME)
                }
                else -> ClaudeLink(write)
            }

        private val THREAD_STARTS = setOf("thread/start", "thread/resume")

        private val VOICE_THREAD = setOf("approvalPolicy", "developerInstructions")

        fun withThread(
            thread: JSONObject,
            write: (String) -> Unit,
        ): (String) -> Unit =
            { line ->
                val message = runCatching { JSONObject(line) }.getOrNull()
                val params = message?.takeIf { it.optString("method") in THREAD_STARTS }?.optJSONObject("params")
                if (params == null) {
                    write(line)
                } else {
                    VOICE_THREAD.forEach(params::remove)
                    thread.keys().forEach { params.put(it, thread.get(it)) }
                    write(message.toString())
                }
            }

        fun command(
            agent: String,
            model: String?,
            system: String?,
            effort: String? = null,
            session: AgentSession? = null,
        ): String {
            require(agent in AGENTS) { "agent(\"$agent\") isn't one of ${AGENTS.joinToString()}" }
            require(model == null || MODEL.matches(model)) { "\"$model\" isn't a model name like haiku, sonnet or opus" }
            require(effort == null || effort in EFFORTS) { "effort \"$effort\" isn't one of ${EFFORTS.joinToString()}" }
            if (agent == "codex") return "exec codex app-server"
            return (session?.let(::sessionStart) ?: "") +
                "exec claude -p --input-format stream-json --output-format stream-json --verbose --include-partial-messages " +
                "--tools '' --setting-sources '' --strict-mcp-config --disable-slash-commands" +
                (if (session == null) " --no-session-persistence" else " ${'$'}S") +
                (model?.let { " --model ${shellQuote(it)}" } ?: "") +
                (effort?.let { " --effort $it" } ?: "") +
                (system?.takeIf { it.isNotBlank() }?.let { " --system-prompt ${shellQuote(it)}" } ?: "")
        }
    }
}

package dev.omalauncher.assistant

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.omalauncher.R
import dev.omalauncher.linux.Proot
import dev.omalauncher.linux.killTree
import dev.omalauncher.voice.Act
import dev.omalauncher.voice.AgentLink
import dev.omalauncher.voice.LinkEvent
import dev.omalauncher.voice.VOICE_LINKS
import java.util.concurrent.Executors

enum class Permission { Ask, Auto, Bypass }

private val RISKY =
    Regex(
        "(?i)(^|[\\s;&|(`/])(rm|rmdir|shred|dd|mkfs\\S*|truncate|kill|pkill|killall|reboot|shutdown|sudo|su|ssh|scp|rsync)(\\s|$)" +
            "|git\\s+(push|reset|clean|checkout\\s+--|restore)|-delete\\b|--force\\b|\\|\\s*(sh|bash)\\b" +
            "|\\b(pacman|yay|apt|apt-get)\\s+(-R|remove|purge)|\\b(npm|cargo|gh)\\s+(publish|release)",
    )

internal fun allows(
    permission: Permission,
    act: Act,
    detail: String,
    judged: Boolean,
): Boolean =
    when (permission) {
        Permission.Bypass -> true
        Permission.Ask -> false
        Permission.Auto ->
            !judged &&
                when (act.verb) {
                    Act.Verb.Delete, Act.Verb.Tool -> false
                    Act.Verb.Run -> !RISKY.containsMatchIn(act.what) && !RISKY.containsMatchIn(detail)
                    else -> true
                }
    }

@MainThread
class AgentRun(
    private val context: Context,
    private val proot: Proot,
    val bin: String,
    resume: String?,
    private val permission: () -> Permission,
    private val events: Events,
) {
    interface Events {
        fun session(
            run: AgentRun,
            id: String,
        )

        fun writing(
            run: AgentRun,
            text: String,
            pause: Boolean,
        )

        fun replied(
            run: AgentRun,
            text: String,
        )

        fun asks(
            run: AgentRun,
            pending: Pending,
        )

        fun failed(
            run: AgentRun,
            message: String,
        )

        fun changed(run: AgentRun)
    }

    data class Pending(
        val id: String,
        val what: String,
        val question: String? = null,
        val choices: List<String> = emptyList(),
        val act: Act? = null,
        val detail: String = "",
    )

    var task by mutableStateOf("")
        private set
    var now by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var since by mutableLongStateOf(0L)
        private set
    val steps = mutableStateListOf<String>()
    val asks = mutableStateListOf<Pending>()
    val queue = mutableStateListOf<String>()

    private var session: String? = resume
    private var link: AgentLink? = null
    private var process: Process? = null
    private val reply = StringBuilder()
    private var gap = false
    private var judged = false
    private var live = false
    private var stopping = false
    private var sent = ""
    private val main = Handler(Looper.getMainLooper())
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "assistant-write").apply { isDaemon = true } }

    val alive get() = process?.isAlive == true

    fun warm() {
        if (!alive) start()
    }

    fun give(text: String) {
        val l = link
        when {
            !busy -> begin(text)
            l?.foldsPrompts == true && !stopping -> l.prompt(text)
            else -> {
                queue += text
                events.changed(this)
            }
        }
    }

    fun split() {
        reply.clear()
        gap = false
    }

    fun stop() {
        queue.clear()
        for (a in asks.toList()) answer(a.id, false)
        if (busy) {
            stopping = true
            link?.cancel()
        }
    }

    fun permissionChanged() {
        if (bin == CLAUDE) process?.let { p -> writer.execute { write(p, MODE.format(System.nanoTime(), claudeMode())) } }
        for (a in asks.toList()) if (a.act != null && allows(permission(), a.act, a.detail, false)) answer(a.id, true)
    }

    private fun claudeMode() = if (permission() == Permission.Auto) "auto" else "default"

    fun answer(
        id: String,
        allow: Boolean,
        instead: String? = null,
    ) {
        val p = asks.firstOrNull { it.id == id } ?: return
        asks.remove(p)
        if (p.question != null) {
            link?.answerQuestion(id, instead.takeIf { allow })
        } else if (link?.answer(id, allow, false, instead) == false && instead != null) {
            queue.add(0, instead)
        }
        events.changed(this)
    }

    fun close() {
        val p = process
        process = null
        link = null
        busy = false
        asks.clear()
        if (p != null) writer.execute { killTree(p) }
        writer.shutdown()
    }

    private fun begin(text: String) {
        if (!alive && !start()) return
        task = title(text)
        now = context.getString(R.string.assistant_agent_starting)
        steps.clear()
        split()
        stopping = false
        sent = text
        busy = true
        since = System.currentTimeMillis()
        link?.prompt(text)
        events.changed(this)
    }

    private fun start(): Boolean {
        val make = VOICE_LINKS[bin] ?: return false.also { events.failed(this, bin) }
        var to: Process? = null
        val l = make { line -> to?.let { p -> writer.execute { write(p, line) } } }
        val p =
            runCatching { proot.process(l.command(session) + if (bin == CLAUDE) " --permission-mode ${claudeMode()}" else "").redirectErrorStream(false).start() }.getOrElse {
                events.failed(this, it.message.orEmpty())
                return false
            }
        process = p
        to = p
        link = l
        live = false
        judged = false
        handle(l.open(session))
        Thread({
            runCatching { p.inputStream.bufferedReader().forEachLine { line -> main.post { if (process === p) read(l, line) } } }
            runCatching { p.waitFor() }
            main.post { if (process === p) exited() }
        }, "assistant-read").apply { isDaemon = true }.start()
        Thread({ runCatching { p.errorStream.bufferedReader().forEachLine { Log.i(TAG, "$bin: $it") } } }, "assistant-err").apply { isDaemon = true }.start()
        return true
    }

    private fun read(
        l: AgentLink,
        line: String,
    ) {
        if (bin == CLAUDE && line.startsWith(SYSTEM_LINE)) {
            live = true
            CLAUDE_MODE.find(line)?.let { judged = it.groupValues[1] == "auto" }
        }
        handle(l.read(line))
    }

    private fun write(
        p: Process,
        line: String,
    ) {
        runCatching {
            p.outputStream.write((line + "\n").toByteArray())
            p.outputStream.flush()
        }.onFailure { Log.w(TAG, "couldn't write to $bin", it) }
    }

    private fun exited() {
        process = null
        link = null
        asks.clear()
        if (busy) {
            busy = false
            queue.clear()
            events.failed(this, context.getString(R.string.assistant_agent_exited))
        }
        events.changed(this)
    }

    private fun broke(message: String) {
        val p = process
        process = null
        link = null
        busy = false
        asks.clear()
        queue.clear()
        if (p != null) writer.execute { killTree(p) }
        events.failed(this, message)
    }

    private fun handle(list: List<LinkEvent>) {
        for (e in list) {
            when (e) {
                is LinkEvent.Session -> {
                    session = e.id
                    events.session(this, e.id)
                }
                is LinkEvent.Text -> {
                    busy = true
                    if (gap && reply.isNotEmpty()) reply.append("\n\n")
                    gap = false
                    reply.append(e.text)
                    events.writing(this, reply.toString(), false)
                }
                is LinkEvent.Step -> {
                    if (!e.sub) busy = true
                    if (!gap && reply.isNotEmpty()) events.writing(this, reply.toString(), true)
                    gap = true
                    val said = describe(e.act)
                    now = said
                    if (!e.sub) steps += said
                    while (steps.size > 30) steps.removeAt(0)
                }
                is LinkEvent.Ask -> decide(e)
                is LinkEvent.Question -> {
                    val p = Pending(e.id, e.question, e.question, e.choices)
                    asks += p
                    events.asks(this, p)
                    now = context.getString(R.string.assistant_agent_waiting)
                }
                is LinkEvent.Done -> done(e)
                is LinkEvent.Failed -> if (busy) broke(e.message) else events.failed(this, e.message)
                is LinkEvent.Retrying -> now = context.getString(R.string.assistant_agent_retrying)
                else -> {}
            }
        }
        events.changed(this)
    }

    private fun decide(e: LinkEvent.Ask) {
        if (allows(permission(), e.act, e.detail, judged)) {
            link?.answer(e.id, true, false, null)
            return
        }
        val p = Pending(e.id, describe(e.act) + (e.detail.takeIf { it.isNotBlank() && it != e.act.what }?.let { ": $it" } ?: ""), act = e.act, detail = e.detail)
        asks += p
        events.asks(this, p)
        now = context.getString(R.string.assistant_agent_waiting)
    }

    private fun done(e: LinkEvent.Done) {
        busy = false
        asks.clear()
        val text = reply.toString().trim()
        split()
        if (e.error != null && bin == CLAUDE && session != null && !live && !stopping) return afresh()
        val stopped = stopping || e.cancelled
        stopping = false
        when {
            text.isNotEmpty() -> events.replied(this, text)
            stopped -> {}
            e.error != null -> events.failed(this, e.error)
        }
        if (queue.isNotEmpty()) begin(queue.removeAt(0))
    }

    private fun afresh() {
        val p = process
        process = null
        link = null
        session = null
        if (p != null) writer.execute { killTree(p) }
        if (sent.isNotEmpty()) begin(sent)
    }

    fun describe(act: Act): String {
        val id =
            when (act.verb) {
                Act.Verb.Run -> R.string.voice_do_run
                Act.Verb.Read -> R.string.voice_do_read
                Act.Verb.Write -> R.string.voice_do_write
                Act.Verb.Edit -> R.string.voice_do_edit
                Act.Verb.Delete -> R.string.voice_do_delete
                Act.Verb.Search -> R.string.voice_do_search
                Act.Verb.SearchWeb -> R.string.voice_do_web
                Act.Verb.Subtask -> R.string.voice_do_subtask
                Act.Verb.Plan -> R.string.voice_do_plan
                Act.Verb.Tool -> if (act.what.isEmpty()) R.string.voice_do_tool_unknown else R.string.voice_do_tool
            }
        return context.getString(id, act.what)
    }

    private fun title(text: String): String {
        val first = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
        return if (first.length <= TITLE) first else first.take(TITLE).substringBeforeLast(' ') + "…"
    }

    companion object {
        private const val TAG = "assistant"

        private const val TITLE = 48

        private const val CLAUDE = "claude"

        private const val SYSTEM_LINE = "{\"type\":\"system\""

        private val CLAUDE_MODE = Regex("\"permissionMode\":\"([a-zA-Z]+)\"")

        private const val MODE = "{\"type\":\"control_request\",\"request_id\":\"mode%d\",\"request\":{\"subtype\":\"set_permission_mode\",\"mode\":\"%s\"}}"
    }
}

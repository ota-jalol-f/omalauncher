package dev.omalauncher.widgets.runtime

import android.util.Log
import androidx.compose.runtime.snapshotFlow
import dev.omalauncher.voice.LinkEvent
import dev.omalauncher.widgets.lang.Ev
import dev.omalauncher.widgets.lang.Global
import dev.omalauncher.widgets.lang.Lst
import dev.omalauncher.widgets.lang.Null
import dev.omalauncher.widgets.lang.Num
import dev.omalauncher.widgets.lang.Obj
import dev.omalauncher.widgets.lang.Program
import dev.omalauncher.widgets.lang.Str
import dev.omalauncher.widgets.lang.Trigger
import dev.omalauncher.widgets.lang.Value
import dev.omalauncher.widgets.lang.bool
import dev.omalauncher.widgets.lang.num
import dev.omalauncher.widgets.lang.text
import dev.omalauncher.widgets.lang.textOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class WidgetAgents(
    private val program: Program,
    private val services: Services,
    private val idleMs: Long,
    private val evaluate: (Ev, String) -> Value,
    private val write: (Int, Value) -> Unit,
    private val report: (String) -> Unit,
    private val fire: (Int, Trigger, List<Value>) -> Unit,
    private val turned: () -> Unit,
) {
    private class AgentTurn(
        val text: String,
        val id: Value,
        val images: List<String> = emptyList(),
    )

    private val resets = java.util.concurrent.ConcurrentHashMap<Int, () -> Unit>()

    private val askers = java.util.concurrent.ConcurrentHashMap<Int, (AgentTurn) -> Boolean>()

    private val beforeReady = java.util.concurrent.ConcurrentHashMap<Int, MutableList<AgentTurn>>()

    private val stoppers = java.util.concurrent.ConcurrentHashMap<Int, () -> Unit>()

    private val agentSessions = java.util.concurrent.ConcurrentHashMap<Int, Pair<String, String>>()

    private val forgetNext: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    suspend fun converse(
        slot: Int,
        g: Global.Source,
    ) {
        val each = program.triggers.withIndex().filter { it.value.each == slot }
        val restarts = MutableStateFlow(0)
        resets[slot] = {
            beforeReady.remove(slot)
            forgetNext.add(slot)
            agentSessions.remove(slot)
            restarts.update { it + 1 }
        }
        try {
            combine(snapshotFlow { Triple(evaluate(g.arg!!, g.name), g.options?.let { evaluate(it, g.name) }, services.agentDefaults()) }, restarts) { a, _ -> a }
                .collectLatest { (agent, options, defaults) ->
                    val fields = (options as? Obj)?.fields.orEmpty()
                    val claude = agent.toString() == "claude"
                    val model = fields["model"].textOrNull() ?: defaults.first.takeIf { claude }
                    val system = fields["system"].textOrNull()
                    val effort = fields["effort"].textOrNull() ?: defaults.second.takeIf { claude }
                    val session = agentSession(slot, agent.toString(), fields["session"].textOrNull()?.takeIf { it.isNotBlank() }, "$model\n$system\n$effort")
                    var wait = RETRY_MS
                    while (true) {
                        val began = System.currentTimeMillis()
                        try {
                            talk(slot, each, agent.toString(), model, system, effort, session)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            report("${g.name}: ${e.message ?: e}")
                        }
                        if (System.currentTimeMillis() - began > STEADY_MS) wait = RETRY_MS
                        delay(wait)
                        wait = (wait * 2).coerceAtMost(MAX_RETRY_MS)
                    }
                }
        } finally {
            resets.remove(slot)
            askers.remove(slot)
            stoppers.remove(slot)
        }
    }

    private fun agentSession(
        slot: Int,
        agent: String,
        named: String?,
        setup: String,
    ): AgentSession? {
        if (agent != "claude") return null
        if (named != null) return AgentSession(java.util.UUID.nameUUIDFromBytes("${program.name}\n$named".toByteArray()).toString(), kept = true)
        val id = agentSessions.compute(slot) { _, old -> old?.takeIf { it.first == setup } ?: (setup to java.util.UUID.randomUUID().toString()) }!!.second
        return AgentSession(id, kept = false)
    }

    private suspend fun talk(
        slot: Int,
        each: List<IndexedValue<Trigger>>,
        agent: String,
        model: String?,
        system: String?,
        effort: String?,
        session: AgentSession?,
    ) {
        val reply = StringBuilder()
        var ready = false
        var busy = false
        var error: String? = null
        var noise: String? = null
        var sentAt = 0L
        var firstMs: Long? = null
        var ms: Long? = null
        var id: Value = Null
        fun num(v: Long?) = v?.let { Num(it.toDouble()) } ?: Null
        fun show() =
            write(
                slot,
                Obj(
                    mapOf(
                        "ready" to bool(ready),
                        "busy" to bool(busy),
                        "text" to Str(reply.toString()),
                        "sentences" to Lst(AgentChat.sentences(reply.toString(), !busy).map(::Str)),
                        "error" to (error?.let(::Str) ?: Null),
                        "firstMs" to num(firstMs),
                        "ms" to num(ms),
                        "id" to id,
                    ),
                ),
            )
        val pending = Channel<AgentTurn>(Channel.UNLIMITED)
        askers[slot] = { pending.trySend(it).isSuccess }
        beforeReady.remove(slot)?.let { waiting -> synchronized(waiting) { waiting.forEach { pending.trySend(it) } } }
        val recent = ArrayDeque<Long>()
        val name = program.globals[slot].name

        suspend fun live(first: AgentTurn?): Boolean {
            val input = Channel<String>(Channel.UNLIMITED)
            val answered = Channel<Unit>(Channel.CONFLATED)
            val link = AgentChat.link(agent, model, system) { input.trySend(it) }
            val lines = services.converse(agent, model, system, effort, session?.copy(forget = forgetNext.remove(slot)), input)
            var interrupted = false
            var slept = false
            var heardAt = android.os.SystemClock.elapsedRealtime()
            coroutineScope {
                ready = LinkEvent.Ready in link.open(null) || ready
                show()
                stoppers[slot] = {
                    if (busy) {
                        interrupted = true
                        link.cancel()
                    }
                }
                val reading =
                    launch {
                        try {
                            lines.collect { line ->
                                heardAt = android.os.SystemClock.elapsedRealtime()
                                if (!line.startsWith("{")) noise = line.takeIf { it.isNotBlank() } ?: noise
                                for (ev in link.read(line)) {
                                    when (ev) {
                                        is LinkEvent.Text -> {
                                            if (firstMs == null) firstMs = android.os.SystemClock.elapsedRealtime() - sentAt
                                            reply.append(ev.text)
                                            error = null
                                            show()
                                        }
                                        is LinkEvent.Retrying -> {
                                            error = ev.error
                                            show()
                                        }
                                        is LinkEvent.Ready -> {
                                            ready = true
                                            show()
                                        }
                                        is LinkEvent.Failed -> {
                                            android.util.Log.i("widgets", "${program.name}: $agent failed: ${ev.message}")
                                            busy = false
                                            error = if (interrupted) null else ev.message.ifEmpty { "$agent failed" }
                                            show()
                                            answered.trySend(Unit)
                                        }
                                        is LinkEvent.Ask -> link.answer(ev.id, allow = false, always = false, instead = null)
                                        is LinkEvent.Done -> {
                                            android.util.Log.i("widgets", "${program.name}: $agent answered in ${android.os.SystemClock.elapsedRealtime() - sentAt}ms${ev.error?.let { ", failing: $it" } ?: ""}${if (interrupted) ", interrupted" else ""}")
                                            ms = android.os.SystemClock.elapsedRealtime() - sentAt
                                            busy = false
                                            error = if (interrupted) null else ev.error
                                            show()
                                            dev.omalauncher.linux.DebugLog.words("widgets") { "${program.name} ← $agent: $reply" }
                                            if (ev.error == null && !interrupted) for ((i, t) in each) fire(i, t, listOf(Str(reply.toString()), Null))
                                            answered.trySend(Unit)
                                        }
                                        else -> {}
                                    }
                                }
                            }
                        } catch (e: java.io.IOException) {
                            noise = e.message ?: noise
                        }
                    }
                val turns =
                    launch {
                        var next = first
                        while (true) {
                            val turn =
                                next ?: if (session != null) {
                                    withTimeoutOrNull(idleMs) { pending.receive() }
                                } else {
                                    pending.receive()
                                }
                            next = null
                            if (turn == null) {
                                slept = true
                                android.util.Log.i("widgets", "${program.name}: $name sleeps after ${idleMs / 1000}s without a message")
                                reading.cancel()
                                break
                            }
                            val now = System.currentTimeMillis()
                            while (recent.isNotEmpty() && now - recent.first() > 60_000) recent.removeFirst()
                            if (recent.size >= MAX_AGENT_TURNS_PER_MINUTE) {
                                report("$name: over $MAX_AGENT_TURNS_PER_MINUTE messages a minute to the agent; this one was skipped")
                                continue
                            }
                            recent.addLast(now)
                            turned()
                            busy = true
                            interrupted = false
                            id = turn.id
                            reply.setLength(0)
                            sentAt = android.os.SystemClock.elapsedRealtime()
                            firstMs = null
                            ms = null
                            error = null
                            show()
                            if (turn.images.isEmpty()) {
                                link.prompt(turn.text)
                            } else if (agent != "claude") {
                                report("$name: images go to agent(\"claude\") only, so $agent got the text alone")
                                link.prompt(turn.text)
                            } else {
                                val encoded = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { turn.images.mapNotNull { p -> services.guestFile(p)?.let(AgentImages::encode) } }
                                if (encoded.size < turn.images.size) report("$name: ${turn.images.size - encoded.size} of the images couldn't be read, so the agent got the rest")
                                input.trySend(AgentChat.claudeMessage(turn.text, encoded))
                            }
                            heardAt = android.os.SystemClock.elapsedRealtime()
                            var silent = false
                            while (withTimeoutOrNull(AGENT_SILENT_MS / 6) { answered.receive() } == null) {
                                if (android.os.SystemClock.elapsedRealtime() - heardAt > AGENT_SILENT_MS) {
                                    silent = true
                                    break
                                }
                            }
                            if (silent) {
                                android.util.Log.w("widgets", "${program.name}: $name said nothing for ${AGENT_SILENT_MS / 1000}s, so it's restarted")
                                busy = false
                                error = "$agent stopped answering"
                                show()
                                slept = true
                                reading.cancel()
                                break
                            }
                        }
                    }
                reading.join()
                turns.cancel()
            }
            stoppers.remove(slot)
            return slept
        }

        try {
            var first: AgentTurn? = null
            while (true) {
                val slept =
                    try {
                        live(first)
                    } catch (e: IllegalArgumentException) {
                        error = e.message
                        show()
                        awaitCancellation()
                    }
                if (!slept) break
                first = pending.receive()
                android.util.Log.i("widgets", "${program.name}: $name wakes for a message")
            }
        } finally {
            askers.remove(slot)
            if (slot !in forgetNext) {
                val left = generateSequence { pending.tryReceive().getOrNull() }.toList()
                if (left.isNotEmpty()) beforeReady.getOrPut(slot) { java.util.Collections.synchronizedList(ArrayList()) }.addAll(0, left)
            }
        }
        ready = false
        busy = false
        error = if (noise?.contains("command not found") == true) "Claude Code isn't installed in this Linux" else noise ?: "$agent stopped"
        show()
    }

    fun interrupt(slot: Int) {
        stoppers[slot]?.invoke()
    }

    fun send(
        slot: Int,
        message: Value,
        id: Value,
    ) {
        if (message == Null) return resets[slot]?.invoke() ?: Unit
        android.util.Log.i("widgets", "${program.name}: sends ${message.toString().length} chars to ${program.globals[slot].name}${if (askers[slot] == null) ", which is starting" else ""}")
        dev.omalauncher.linux.DebugLog.words("widgets") { "${program.name} → ${program.globals[slot].name}: $message" }
        val fields = (message as? Obj)?.fields?.takeIf { "images" in it }
        val turn =
            if (fields == null) {
                AgentTurn(message.toString(), id)
            } else {
                val images = (fields["images"] as? Lst)?.items?.filter { it != Null }?.map { it.toString() } ?: return report("send: images is a list of photo paths, like {text: q, images: [shot]}")
                AgentTurn(fields["text"]?.takeIf { it != Null }?.toString().orEmpty(), id, images)
            }
        val ask = askers[slot]
        if (ask == null) {
            val waiting = beforeReady.getOrPut(slot) { java.util.Collections.synchronizedList(ArrayList()) }
            if (waiting.size >= MAX_AGENT_TURNS_PER_MINUTE) return report("send: ${program.globals[slot].name} is starting and already has $MAX_AGENT_TURNS_PER_MINUTE messages waiting")
            waiting += turn
            return
        }
        if (!ask(turn)) report("send: ${program.globals[slot].name} has stopped")
    }

    private companion object {
        const val RETRY_MS = 1_000L

        const val MAX_RETRY_MS = 60_000L

        const val STEADY_MS = 30_000L

        const val MAX_AGENT_TURNS_PER_MINUTE = 20

        const val AGENT_SILENT_MS = 180_000L
    }
}

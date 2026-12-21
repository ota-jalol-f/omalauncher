package dev.omalauncher.widgets.runtime

import androidx.compose.runtime.snapshots.Snapshot
import dev.omalauncher.widgets.lang.Compiler
import dev.omalauncher.widgets.lang.Lst
import dev.omalauncher.widgets.lang.Null
import dev.omalauncher.widgets.lang.Num
import dev.omalauncher.widgets.lang.Obj
import dev.omalauncher.widgets.lang.Str
import dev.omalauncher.widgets.lang.Value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.Collections

class AgentLifeTest {
    private val log = Collections.synchronizedList(ArrayList<String>())

    private val base = Proxy.newProxyInstance(Services::class.java.classLoader, arrayOf(Services::class.java)) { _, _, _ -> null } as Services

    private fun line(vararg pairs: Pair<String, Any>) = JSONObject(pairs.toMap()).toString()

    private fun delta(text: String) = line("type" to "stream_event", "parent_tool_use_id" to JSONObject.NULL, "event" to JSONObject(mapOf("type" to "content_block_delta", "delta" to JSONObject(mapOf("type" to "text_delta", "text" to text)))))

    private var defaults: Pair<String?, String?> = null to null

    private val services =
        object : Services by base {
            override fun agentDefaults() = defaults

            override fun converse(
                agent: String,
                model: String?,
                system: String?,
                effort: String?,
                session: AgentSession?,
                input: ReceiveChannel<String>,
            ): Flow<String> =
                flow {
                    log += "start ${session?.id?.take(8)} kept=${session?.kept} forget=${session?.forget} model=$model effort=$effort"
                    try {
                        for (message in input) {
                            val m = JSONObject(message)
                            when (m.optString("type")) {
                                "control_request" ->
                                    if (m.getJSONObject("request").optString("subtype") == "interrupt") {
                                        emit(line("type" to "result", "subtype" to "error_during_execution", "is_error" to true, "result" to ""))
                                    }
                                "user" -> {
                                    val text = m.getJSONObject("message").optString("content")
                                    emit(line("type" to "system", "subtype" to "init"))
                                    if (text == "slow") {
                                        emit(delta("half an ans"))
                                    } else {
                                        emit(delta("re:$text"))
                                        emit(line("type" to "result", "subtype" to "success", "is_error" to false, "result" to "re:$text"))
                                    }
                                }
                            }
                        }
                    } finally {
                        log += "end"
                    }
                }
        }

    private val src =
        "widget \"t\" {\n meta { owl: 30.1 }\n source ag = agent(\"claude\", {session: \"menu\"})\n state n = 0\n state halt = 0\n state got = []\n" +
            " on n { if n > 0 { send(ag, n == 3 ? \"slow\" : \"m\" + n, {bubble: n}) } }\n on halt { if halt > 0 { interrupt(ag) } }\n" +
            " on ag each { got = got + [{id: ag.id.bubble, text: value}] }\n Text { text: ag.text } }"

    private fun WidgetInstance.slot(name: String) = program.globals.indexOfFirst { it.name == name }

    private fun WidgetInstance.agent() = (read(slot("ag")) as Obj).fields

    private fun starts() = synchronized(log) { log.count { it.startsWith("start") } }

    private suspend fun until(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!check()) {
            if (System.currentTimeMillis() > end) throw AssertionError("$what; log: ${synchronized(log) { log.toList() }}")
            delay(10)
        }
    }

    @Test fun repliesKeepTheirIdsTheAgentSleepsWakesAndStops() =
        runBlocking {
            val w = WidgetInstance(Compiler.compile(src), services, { log += "REPORT $it" }, agentIdleMs = 400)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            scope.launch { while (isActive) { Snapshot.sendApplyNotifications(); delay(5) } }
            w.start(scope) { true }
            try {
                until("it starts as the widget shows") { starts() == 1 }
                w.write(w.slot("n"), Num(1.0))
                until("the first reply") { (w.read(w.slot("got")) as Lst).items.size == 1 }
                assertEquals(Obj(mapOf("id" to Num(1.0), "text" to Str("re:m1"))), (w.read(w.slot("got")) as Lst).items[0])
                assertEquals(Obj(mapOf("bubble" to Num(1.0))), w.agent()["id"])

                until("it sleeps when nothing comes") { log.contains("end") }
                assertEquals(1, starts())
                assertEquals(Str("re:m1"), w.agent()["text"])
                assertEquals(dev.omalauncher.widgets.lang.TRUE, w.agent()["ready"])

                w.write(w.slot("n"), Num(2.0))
                until("it wakes for the next message") { (w.read(w.slot("got")) as Lst).items.size == 2 }
                assertEquals(2, starts())
                val sessions = synchronized(log) { log.filter { it.startsWith("start") }.map { it.split(" ")[1] } }
                assertEquals(sessions[0], sessions[1])
                assertTrue(log.toString(), log.first { it.startsWith("start") }.contains("kept=true forget=false"))

                w.write(w.slot("n"), Num(3.0))
                until("the slow reply begins") { w.agent()["text"] == Str("half an ans") }
                w.write(w.slot("halt"), Num(1.0))
                until("it stops") { w.agent()["busy"] == dev.omalauncher.widgets.lang.FALSE }
                assertEquals(Null, w.agent()["error"])
                assertEquals(2, (w.read(w.slot("got")) as Lst).items.size)
                assertEquals(emptyList<String>(), log.filter { it.startsWith("REPORT") })
            } finally {
                w.stop()
                scope.cancel()
            }
        }

    @Test fun aWidgetWithoutItsOwnModelTakesTheLaunchersChoice() =
        runBlocking {
            defaults = "haiku" to "low"
            for ((options, expected) in listOf("" to "model=haiku effort=low", ", {model: \"opus\"}" to "model=opus effort=low", ", {effort: \"high\"}" to "model=haiku effort=high")) {
                log.clear()
                val w = WidgetInstance(Compiler.compile("widget \"t\" {\n meta { owl: 30.1 }\n source ag = agent(\"claude\"$options)\n Text { text: ag.text } }"), services, { log += "REPORT $it" })
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                w.start(scope) { true }
                try {
                    until("it starts") { starts() == 1 }
                    assertTrue(log.toString(), log.first { it.startsWith("start") }.endsWith(expected))
                } finally {
                    w.stop()
                    scope.cancel()
                }
            }
        }

    @Test fun aMessageSentWhileTheAgentStartsWaitsForIt() =
        runBlocking {
            val w = WidgetInstance(Compiler.compile(src), services, { log += "REPORT $it" })
            w.send(w.slot("ag"), Str("early"), Num(5.0))
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            scope.launch { while (isActive) { Snapshot.sendApplyNotifications(); delay(5) } }
            w.start(scope) { true }
            try {
                until("the early message is answered") { (w.read(w.slot("got")) as Lst).items.size == 1 }
                assertEquals(Obj(mapOf("id" to Null, "text" to Str("re:early"))), (w.read(w.slot("got")) as Lst).items[0])
                assertEquals(Num(5.0), w.agent()["id"])
                assertEquals(emptyList<String>(), log.filter { it.startsWith("REPORT") })
            } finally {
                w.stop()
                scope.cancel()
            }
        }
}


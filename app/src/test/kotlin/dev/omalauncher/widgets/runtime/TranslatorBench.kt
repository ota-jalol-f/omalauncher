package dev.omalauncher.widgets.runtime

import androidx.compose.runtime.snapshots.Snapshot
import dev.omalauncher.widgets.lang.Compiler
import dev.omalauncher.widgets.lang.Lst
import dev.omalauncher.widgets.lang.Null
import dev.omalauncher.widgets.lang.Num
import dev.omalauncher.widgets.lang.Obj
import dev.omalauncher.widgets.lang.Str
import dev.omalauncher.widgets.lang.Value
import dev.omalauncher.widgets.lang.bool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

class TranslatorBench {
    private val jobs = File("../bench/sim/jobs.json")

    private val go = File("../bench/sim/go")

    @Test fun run() {
        assumeTrue(go.delete() && jobs.exists())
        val spec = JSONObject(jobs.readText())
        val list = spec.getJSONArray("jobs")
        val gate = Semaphore(spec.optInt("parallel", 4))
        runBlocking(Dispatchers.Default) {
            (0 until list.length()).map { i ->
                val job = list.getJSONObject(i)
                async { gate.withPermit { one(job, spec.optString("widget", "../fork/samples/translator.owl")) } }
            }.awaitAll()
        }
    }

    private class Clock {
        val start = System.nanoTime()

        fun now() = (System.nanoTime() - start) / 1e9
    }

    private fun speech(
        partial: String,
        phrases: List<JSONObject>,
    ): Value =
        Obj(
            mapOf(
                "available" to bool(true), "listening" to bool(true), "text" to Str(""), "partial" to Str(partial), "final" to Str(""), "error" to Null,
                "language" to Str("zh-TW"), "engine" to Str("sensevoice"),
                "phrases" to
                    Lst(
                        phrases.map {
                            Obj(
                                mapOf(
                                    "text" to Str(it.getString("text")), "language" to Str("zh-TW"), "ms" to Num(300.0),
                                    "speaker" to (if (it.isNull("speaker")) Null else Str(it.getString("speaker"))), "more" to bool(it.optBoolean("more")),
                                ),
                            )
                        },
                    ),
                "models" to Obj(mapOf("voices" to bool(true), "parakeet" to bool(true))),
            ),
        )

    private fun plain(v: Value?): Any? =
        when (v) {
            null, Null -> JSONObject.NULL
            is Str -> v.v
            is Num -> v.v
            is dev.omalauncher.widgets.lang.Bool -> v.v
            is Lst -> JSONArray(v.items.map(::plain))
            is Obj -> JSONObject(v.fields.mapValues { plain(it.value) })
            else -> v.toString()
        }

    private suspend fun one(
        job: JSONObject,
        widget: String,
    ) {
        val events = JSONObject(File(job.getString("events")).readText()).getJSONArray("events")
        val out = File(job.getString("out")).also { it.parentFile.mkdirs() }.printWriter()
        val clock = Clock()
        val said = MutableStateFlow(speech("", emptyList()))
        fun log(kind: String, data: Any?) = synchronized(out) { out.println(JSONObject(mapOf("t" to clock.now(), "kind" to kind, "data" to data)).toString()) }
        val base =
            Proxy.newProxyInstance(Services::class.java.classLoader, arrayOf(Services::class.java)) { _, m, _ ->
                if (m.name == "android") Obj(emptyMap()) else null
            } as Services
        val services =
            object : Services by base {
                override fun speechUpdates(owner: Any): Flow<Value> = said

                override fun converse(
                    agent: String,
                    model: String?,
                    system: String?,
                    effort: String?,
                    session: AgentSession?,
                    input: ReceiveChannel<String>,
                ): Flow<String> {
                    val command = AgentChat.command(agent, model, system, effort, null)
                    return callbackFlow {
                        val process = ProcessBuilder("bash", "-lc", command).redirectError(File("/dev/null")).start()
                        launch(Dispatchers.IO) {
                            for (line in input) {
                                log("send", JSONObject(line).optJSONObject("message")?.opt("content"))
                                process.outputStream.write((line + "\n").toByteArray())
                                process.outputStream.flush()
                            }
                        }
                        launch(Dispatchers.IO) {
                            process.inputStream.bufferedReader().useLines { lines ->
                                lines.forEach { l ->
                                    val o = runCatching { JSONObject(l) }.getOrNull()
                                    if (o?.optString("type") == "result") log("result", JSONObject(mapOf("text" to o.optString("result"), "usage" to o.opt("usage"), "cost" to o.opt("total_cost_usd"), "ms" to o.opt("duration_ms"))))
                                    send(l)
                                }
                            }
                            close()
                        }
                        awaitClose { process.destroyForcibly() }
                    }.flowOn(Dispatchers.IO)
                }
            }
        val src = File(widget).readText()
        val w = WidgetInstance(Compiler.compile(src), services, { log("report", it) })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scope.launch { while (isActive) { Snapshot.sendApplyNotifications(); delay(5) } }
        fun slot(name: String) = w.program.globals.indexOfFirst { it.name == name }
        w.start(scope) { true }
        try {
            Snapshot.withMutableSnapshot {
                w.write(slot("listen"), bool(true))
                w.write(slot("aiModel"), Str(job.optString("model", "haiku")))
            }
            val phrases = w.program.triggers.indexOfFirst { src.startsWith("on said.phrases", it.pos) }
            val until = System.currentTimeMillis() + 60_000
            while ((!w.watching(phrases) || (w.read(slot("tr")) as? Obj)?.fields?.get("ready") != bool(true)) && System.currentTimeMillis() < until) delay(50)
            delay(300)
            val zero = clock.now()
            log("start", job.getString("id"))
            val snap =
                scope.launch {
                    var last = ""
                    while (isActive) {
                        val now = JSONObject(mapOf("entries" to plain(w.read(slot("entries"))), "partial" to (w.read(slot("said")) as Obj).fields["partial"]?.let(::plain)))
                        val s = now.toString()
                        if (s != last) {
                            log("screen", now)
                            last = s
                        }
                        delay(250)
                    }
                }
            val heard = ArrayList<JSONObject>()
            var partial = ""
            for (i in 0 until events.length()) {
                val e = events.getJSONObject(i)
                val wait = e.getDouble("at") - (clock.now() - zero)
                if (wait > 0) delay((wait * 1000).toLong())
                if (e.getString("kind") == "partial") {
                    partial = e.getString("text")
                } else {
                    heard += e
                    partial = ""
                    log("phrase", e)
                }
                said.value = speech(partial, heard.toList())
            }
            delay(job.optLong("tail_ms", 20_000))
            snap.cancel()
            log("screen", JSONObject(mapOf("entries" to plain(w.read(slot("entries"))), "partial" to "")))
            log("end", job.getString("id"))
        } finally {
            w.stop()
            scope.cancel()
            out.close()
        }
    }
}

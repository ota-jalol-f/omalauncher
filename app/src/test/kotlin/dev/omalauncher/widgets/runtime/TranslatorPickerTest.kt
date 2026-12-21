package dev.omalauncher.widgets.runtime

import androidx.compose.runtime.snapshots.Snapshot
import dev.omalauncher.widgets.lang.Bool
import dev.omalauncher.widgets.lang.Builtins
import dev.omalauncher.widgets.lang.Compiler
import dev.omalauncher.widgets.lang.Env
import dev.omalauncher.widgets.lang.Num
import dev.omalauncher.widgets.lang.Obj
import dev.omalauncher.widgets.lang.Value
import dev.omalauncher.widgets.lang.WNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.concurrent.Executors

class TranslatorPickerTest {
    private val starts = Collections.synchronizedList(ArrayList<List<*>>())

    private val errors = Collections.synchronizedList(ArrayList<String>())

    private val base =
        Proxy.newProxyInstance(Services::class.java.classLoader, arrayOf(Services::class.java)) { _, method, args ->
            if (method.name == "speech" && args[1] == "start") starts += args[2] as List<*>
            if (method.name == "android") Obj(mapOf("granted" to Num(0.0))) else null
        } as Services

    private val services =
        object : Services by base {
            override fun speechUpdates(owner: Any): Flow<Value> = MutableStateFlow(Obj(mapOf("listening" to Bool(true))))
        }

    private fun pickers(
        nodes: List<WNode>,
        env: Env,
        w: WidgetInstance,
        out: MutableList<Pair<WNode.Element, Env>>,
        inLanguages: Boolean = false,
    ) {
        for (n in nodes) {
            when (n) {
                is WNode.Element -> {
                    if (inLanguages && "onTap" in n.handlers) out += n to env
                    pickers(n.children, env, w, out, inLanguages)
                }
                is WNode.If -> pickers(n.then + n.orElse, env, w, out, inLanguages)
                is WNode.Lets -> pickers(n.children, env.lets(n.values), w, out, inLanguages)
                is WNode.Use -> pickers(n.body, Env(w, w.root, Array(n.args.size) { i -> { w.eval(n.args[i], env, "parameter") } }), w, out, inLanguages)
                is WNode.For -> {
                    val items = Builtins.iterable(w.eval(n.list, env, "for"))
                    val languages = items.all { (it as? Obj)?.fields?.containsKey("tag") == true }
                    if (languages) items.forEachIndexed { i, v -> pickers(n.body, env.child(v, Num(i.toDouble())), w, out, true) }
                }
                else -> {}
            }
        }
    }

    @Test fun pickingALanguageWhileListeningHearsInThatLanguage() = runBlocking {
        val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val w = WidgetInstance(Compiler.compile(File("../fork/samples/translator.owl").readText()), services, { errors += it })
        val scope = CoroutineScope(SupervisorJob() + main)
        scope.launch { while (isActive) { Snapshot.sendApplyNotifications(); delay(5) } }
        w.start(scope) { true }
        try {
            delay(1000)
            val taps = ArrayList<Pair<WNode.Element, Env>>()
            pickers(w.program.root + w.program.screen.orEmpty(), w.root, w, taps)
            val english = taps.filter { (_, env) -> (env.local(0, 0) as Obj).fields["tag"].toString() == "en-US" }
            assertTrue(english.size >= 2)
            for ((node, env) in english) {
                starts.clear()
                withContext(main) { node.handlers["onTap"]!!.run(env, listOf(Num(120.0), Num(40.0))) }
                assertEquals(errors.toString(), 1, starts.size)
                assertTrue(starts.single().toString(), "en-US" in starts.single().map { it.toString() })
            }
            assertEquals(emptyList<String>(), errors.filter { "language" in it })
        } finally {
            withContext(main) { w.stop() }
            scope.cancel()
            main.close()
        }
    }
}

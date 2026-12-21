package dev.omalauncher.widgets.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import dev.omalauncher.R
import dev.omalauncher.translation.Translation
import dev.omalauncher.widgets.lang.Lst
import dev.omalauncher.widgets.lang.Null
import dev.omalauncher.widgets.lang.Num
import dev.omalauncher.widgets.lang.Obj
import dev.omalauncher.widgets.lang.Str
import dev.omalauncher.widgets.lang.Value
import dev.omalauncher.widgets.lang.bool
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onCompletion
import java.util.Locale
import java.util.WeakHashMap
import java.util.concurrent.Executors

@MainThread
class WidgetTranslator(
    private val context: Context,
) {
    private class State {
        var waiting by mutableIntStateOf(0)

        var last by mutableStateOf<Value>(Null)

        var error by mutableStateOf<String?>(null)
    }

    private val states = WeakHashMap<Any, State>()

    private val keys = WeakHashMap<Any, String>()

    private class Hold {
        var releases: List<() -> Unit> = emptyList()
    }

    private val holds = HashMap<Any, Hold>()

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "translation") }

    private val main = Handler(Looper.getMainLooper())

    private val saved by lazy { context.getSharedPreferences(WARM_PREFS, Context.MODE_PRIVATE) }

    private fun state(owner: Any) = states.getOrPut(owner, ::State)

    fun updates(owner: Any): Flow<Value> =
        snapshotFlow {
            Translation.changes()
            value(owner)
        }.onCompletion { cool(owner) }

    fun value(owner: Any): Value {
        val s = state(owner)
        return Obj(
            mapOf(
                "available" to bool(Translation.available),
                "languages" to Lst(if (Translation.available) Translation.languages(context).map(::Str) else emptyList()),
                "packs" to Lst(if (Translation.available) Translation.packs.map(::pack) else emptyList()),
                "metered" to bool(metered()),
                "busy" to bool(s.waiting > 0),
                "last" to s.last,
                "error" to (s.error?.let(::Str) ?: Null),
            ),
        )
    }

    fun translate(
        owner: Any,
        text: String,
        fromTag: String,
        toTag: String,
        id: Value,
    ) {
        val s = state(owner)
        val from = Translation.code(fromTag)
        val to = Translation.code(toTag)
        keys[owner]?.let { saved.edit().putString(it, "$from|$to").apply() }
        s.waiting++
        Log.i(TAG, "asked $from → $to, ${text.length} chars")
        worker.execute {
            val result = runCatching { Translation.translate(context, text, from, to) }
            main.post {
                s.waiting--
                result
                    .onSuccess {
                        s.error = null
                        dev.omalauncher.linux.DebugLog.words(TAG) { "$from → $to in ${it.ms}ms, id $id: $text ⇒ ${it.text}" }
                        s.last = Obj(mapOf("id" to id, "text" to Str(it.text), "source" to Str(text), "from" to Str(fromTag), "to" to Str(toTag), "ms" to Num(it.ms.toDouble()), "error" to Null))
                    }.onFailure {
                        Log.w(TAG, "translating failed", it)
                        val why =
                            when {
                                it is Translation.MissingModel -> context.getString(R.string.translation_no_model, name(fromTag), name(toTag))
                                !Translation.available -> context.getString(R.string.translation_unavailable)
                                else -> it.message ?: it.toString()
                            }
                        s.error = why
                        dev.omalauncher.linux.DebugLog.words(TAG) { "$from → $to failed, id $id: $text: $why" }
                        s.last = Obj(mapOf("id" to id, "text" to Null, "source" to Str(text), "from" to Str(fromTag), "to" to Str(toTag), "ms" to Null, "error" to Str(why)))
                    }
            }
        }
    }

    private fun pack(p: dev.omalauncher.translation.Pack): Value {
        val f = p.files
        return Obj(
            mapOf(
                "language" to Str(p.language),
                "ready" to bool(p.ready(context)),
                "downloading" to bool(f.downloading),
                "progress" to Num(if (f.size > 0) f.done.toDouble() / f.size else 0.0),
                "size" to Num(f.size.toDouble()),
                "error" to (f.error?.let(::Str) ?: Null),
            ),
        )
    }

    private fun metered() = context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered != false

    fun download(
        language: String,
        touched: Boolean,
    ) {
        val code = Translation.code(language)
        val pack = Translation.packs.firstOrNull { it.language == code } ?: return
        if (pack.ready(context) || pack.files.downloading) return
        if (!touched && (metered() || pack.files.error != null)) return
        Log.i(TAG, "downloading the $code pack${if (touched) "" else " on its own, on Wi-Fi"}")
        pack.files.download(context)
    }

    private fun name(tag: String) = Locale.forLanguageTag(tag).getDisplayName(context.resources.configuration.locales[0])

    fun warm(
        owner: Any,
        key: String,
        hold: Boolean,
    ) {
        keys[owner] = key
        if (hold && holds.containsKey(owner)) return
        val pair = saved.getString(key, null)?.split("|")?.takeIf { it.size == 2 } ?: return
        val mine = if (hold) Hold().also { holds[owner] = it } else null
        worker.execute {
            val held = Translation.warm(context, pair[0], pair[1])
            main.post {
                if (mine != null && holds[owner] === mine) mine.releases = held else held.forEach { it() }
            }
        }
    }

    fun cool(owner: Any) {
        holds.remove(owner)?.releases?.forEach { it() }
    }

    private companion object {
        const val TAG = "translation"

        const val WARM_PREFS = "translation_warm"
    }
}

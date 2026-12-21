package dev.omalauncher.widgets.runtime

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import dev.omalauncher.R
import dev.omalauncher.audio.AudioBus
import dev.omalauncher.hearing.Ask
import dev.omalauncher.hearing.Ears
import dev.omalauncher.hearing.SpeakerBook
import dev.omalauncher.hearing.Heard
import dev.omalauncher.hearing.Listening
import dev.omalauncher.hearing.Phrase
import dev.omalauncher.system.hasPermission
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

@MainThread
class Dictation(
    private val context: Context,
    private val bus: AudioBus,
    private val deaf: (since: Long) -> Boolean = { false },
) {
    private var session by mutableStateOf<Session?>(null)

    var askMic: ((granted: (Boolean) -> Unit) -> Unit)? = null

    private var shown = 0

    init {
        (context.applicationContext as? android.app.Application)?.registerActivityLifecycleCallbacks(
            object : android.app.Application.ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: android.app.Activity) {
                    shown++
                }

                override fun onActivityStopped(activity: android.app.Activity) {
                    if (--shown <= 0 && !activity.isChangingConfigurations) {
                        shown = 0
                        Ears.hide()
                    }
                }

                override fun onActivityCreated(
                    activity: android.app.Activity,
                    savedInstanceState: android.os.Bundle?,
                ) {}

                override fun onActivityResumed(activity: android.app.Activity) {}

                override fun onActivityPaused(activity: android.app.Activity) {}

                override fun onActivitySaveInstanceState(
                    activity: android.app.Activity,
                    outState: android.os.Bundle,
                ) {}

                override fun onActivityDestroyed(activity: android.app.Activity) {}
            },
        )
        context.registerComponentCallbacks(
            object : ComponentCallbacks2 {
                override fun onTrimMemory(level: Int) {
                    @Suppress("DEPRECATION")
                    if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) Ears.trim()
                }

                override fun onConfigurationChanged(newConfig: Configuration) {}

                @Deprecated("Deprecated in Java")
                override fun onLowMemory() = Ears.trim()
            },
        )
    }

    private val keys = HashMap<Any, String>()

    private val wanted = androidx.compose.runtime.mutableStateMapOf<Any, List<Locale>>()

    private fun readiness(owner: Any): Map<String, Value> {
        val languages = wanted[owner] ?: return emptyMap()
        val needs = Ears.needs(context, languages)
        val files = needs.orEmpty().map { it.files }
        val size = files.sumOf { it.size }
        val done = files.sumOf { if (it.downloading) it.done else if (it.downloaded(context)) it.size else 0L }
        return mapOf(
            "ready" to bool(needs?.isEmpty() == true),
            "needs" to Lst(needs.orEmpty().map { Obj(mapOf("name" to Str(it.name), "size" to Num(it.files.size.toDouble()), "downloading" to bool(it.files.downloading), "error" to (it.files.error?.let(::Str) ?: Null))) }),
            "known" to bool(needs != null),
            "downloading" to bool(files.any { it.downloading }),
            "progress" to Num(if (size > 0) done.toDouble() / size else 0.0),
        )
    }

    private val holds = HashMap<Any, AutoCloseable>()

    private val saved by lazy { context.getSharedPreferences(WARM_PREFS, Context.MODE_PRIVATE) }

    private fun lastAsk(key: String): Ask? {
        val parts = saved.getString(key, null)?.split("|") ?: return null
        if (parts.size != 3) return null
        return Ask(parts[0].split(",").filter { it.isNotEmpty() }.map(Locale::forLanguageTag), parts[1], speakers = if (parts[2] == "1") SpeakerBook() else null)
    }

    private fun remember(
        owner: Any,
        ask: Ask,
    ) {
        val key = keys[owner] ?: return
        saved.edit().putString(key, "${ask.languages.joinToString(",") { it.toLanguageTag() }}|${ask.engine}|${if (ask.speakers != null) 1 else 0}").apply()
    }

    fun warm(
        owner: Any,
        key: String,
        hold: Boolean,
    ) {
        keys[owner] = key
        if (hold && holds.containsKey(owner)) return
        val ask = lastAsk(key) ?: return
        val warmth = Ears.warm(context, ask) ?: return
        if (hold) holds[owner] = warmth else warmth.close()
    }

    fun cool(owner: Any) {
        holds.remove(owner)?.close()
    }

    private inner class Session(
        val owner: Any,
        val asked: List<Locale>,
        val engine: String?,
    ) : Heard {
        var listening by mutableStateOf(engine != null)

        var text by mutableStateOf("")

        var partial by mutableStateOf("")

        var final by mutableStateOf("")

        var phrases by mutableStateOf<List<Phrase>>(emptyList())

        var error by mutableStateOf<String?>(null)

        var listener: Listening? = null

        val startedAt = SystemClock.elapsedRealtime()

        var endedAt = Long.MAX_VALUE

        private fun said() = phrases.joinToString(" ") { it.text }

        override fun partial(text: String) {
            if (text != partial) dev.omalauncher.linux.DebugLog.words(TAG) { "partial: $text" }
            partial = text
            this.text = listOf(said(), text).filter { it.isNotBlank() }.joinToString(" ")
        }

        override fun phrase(phrase: Phrase) {
            val echo = deaf(phrase.startedAt)
            Log.i(TAG, "phrase ${if (echo) "dropped as the phone's own echo" else "kept"}: $engine, ${phrase.language ?: "?"}, voice ${phrase.speaker ?: "?"}, ${phrase.text.length} chars, ${phrase.ms}ms after its last word")
            dev.omalauncher.linux.DebugLog.words(TAG) { "heard: ${phrase.text}" }
            if (!echo) phrases = phrases + phrase
            partial = ""
            text = said()
        }

        override fun ended(error: String?) {
            listening = false
            endedAt = SystemClock.elapsedRealtime()
            partial = ""
            if (text.isBlank()) this.error = error
            final = said()
        }

        fun value(available: Boolean) =
            Obj(
                mapOf(
                    "available" to bool(available),
                    "listening" to bool(listening),
                    "text" to Str(text),
                    "partial" to Str(partial),
                    "final" to Str(final),
                    "error" to (error?.let(::Str) ?: Null),
                    "language" to ((phrases.lastOrNull()?.language ?: asked.firstOrNull()?.toLanguageTag())?.let(::Str) ?: Null),
                    "phrases" to Lst(phrases.map { Obj(mapOf("text" to Str(it.text), "language" to (it.language?.let(::Str) ?: Null), "ms" to Num(it.ms.toDouble()), "speaker" to (it.speaker?.let(::Str) ?: Null), "more" to bool(it.more), "parts" to Lst(it.parts.map { p -> Obj(mapOf("speaker" to (p.speaker?.let(::Str) ?: Null), "text" to Str(p.text))) }))) }),
                    "engine" to (engine?.let(::Str) ?: Null),
                ),
            )
    }

    fun listened(owner: Any) = session?.takeIf { it.owner === owner && it.engine != null }?.let { it.startedAt..it.endedAt }

    fun listening(owner: Any) = session?.let { it.owner === owner && it.listening } == true

    fun cut(at: Long) {
        session?.listener?.cut(at)
    }

    fun heard(owner: Any) = session?.takeIf { it.owner === owner }?.final?.takeIf { it.isNotEmpty() }

    fun updates(owner: Any): Flow<Value> =
        snapshotFlow {
            Ears.changes()
            value(owner)
        }.onCompletion {
            if (book?.first === owner) book = null
            if (session?.owner === owner) close()
            cool(owner)
            keys.remove(owner)
            wanted.remove(owner)
            disk.remove(owner)
        }

    private class Disk(
        val stamp: List<Any?>,
        val available: Boolean,
        val fields: Map<String, Value>,
    )

    private val disk = HashMap<Any, Disk>()

    private fun disk(owner: Any): Disk {
        val stamp = listOf(Ears.changes(), wanted[owner])
        disk[owner]?.takeIf { it.stamp == stamp && it.fields["downloading"] != bool(true) }?.let { return it }
        val fields = mapOf("models" to Obj(Ears.downloaded(context).mapValues { bool(it.value) })) + readiness(owner)
        return Disk(stamp, Ears.available(context), fields).also { disk[owner] = it }
    }

    fun value(owner: Any): Value {
        val known = disk(owner)
        val available = known.available
        val v =
            session?.takeIf { it.owner === owner }?.value(available)
                ?: Obj(
                mapOf(
                    "available" to bool(available),
                    "listening" to bool(false),
                    "text" to Str(""),
                    "partial" to Str(""),
                    "final" to Str(""),
                    "error" to Null,
                    "language" to Null,
                    "phrases" to Lst(emptyList()),
                    "engine" to Null,
                ),
            )
        return Obj(v.fields + known.fields)
    }

    fun act(
        owner: Any,
        word: String,
        languages: List<Locale> = emptyList(),
        engine: String = Ears.AUTO,
        pauseMs: Int? = null,
        speakers: Boolean = false,
        turns: Boolean = false,
    ) {
        val mine = session?.takeIf { it.owner === owner && it.listening }
        val ask = { Ask(languages, engine, pauseMs ?: Ask.DEFAULT_PAUSE_MS, if (speakers || turns) book(owner) else null, turns) }
        when (word) {
            "start" -> start(owner, ask().also { remember(owner, it) })
            "toggle" -> if (mine != null) mine.listener?.stop() else start(owner, ask().also { remember(owner, it) })
            "stop" -> mine?.listener?.stop()
            "cancel" -> if (mine != null) close()
            "prepare" -> wanted[owner] = languages
            "download" -> {
                wanted[owner] = languages
                Ears.needs(context, languages).orEmpty().forEach { if (!it.files.downloading) it.files.download(context) }
            }
        }
    }

    private var book: Pair<Any, SpeakerBook>? = null

    private fun book(owner: Any) = book?.takeIf { it.first === owner }?.second ?: SpeakerBook().also { book = owner to it }

    private fun close() {
        session?.listener?.cancel()
        session = null
    }

    private fun start(
        owner: Any,
        ask: Ask,
    ) {
        if (context.hasPermission(Manifest.permission.RECORD_AUDIO)) return listen(owner, ask)
        val asking = askMic ?: return denied(owner, ask.languages)
        asking { granted -> if (granted) listen(owner, ask) else denied(owner, ask.languages) }
    }

    private fun listen(
        owner: Any,
        ask: Ask,
    ) {
        close()
        val languages = ask.languages
        val engine = Ears.pick(context, ask)
        if (engine == null) {
            val names = languages.ifEmpty { listOf(Locale.getDefault()) }.joinToString { it.getDisplayLanguage(context.resources.configuration.locales[0]) }
            Log.i(TAG, "no model hears ${languages.joinToString { it.toLanguageTag() }} with ${ask.engine}")
            session = Session(owner, languages, null).also { it.error = context.getString(R.string.hearing_no_model, names) }
            return
        }
        Log.i(TAG, "listening with ${engine.id} in ${languages.joinToString { it.toLanguageTag() }.ifEmpty { "the phone's language" }}, ${ask.pauseMs}ms pauses${if (ask.speakers != null) ", telling voices apart" else ""}")
        val s = Session(owner, languages, engine.id)
        session = s
        s.listener = engine.listen(context, bus, ask, s)
    }

    private fun denied(
        owner: Any,
        languages: List<Locale>,
    ) {
        close()
        session = Session(owner, languages, null).also { it.error = context.getString(R.string.prompt_speech_mic_permission) }
    }

    private companion object {
        const val TAG = "speech"

        const val WARM_PREFS = "speech_warm"
    }
}

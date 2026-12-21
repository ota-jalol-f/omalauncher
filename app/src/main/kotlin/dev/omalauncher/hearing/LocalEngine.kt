package dev.omalauncher.hearing

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentification
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import dev.omalauncher.BuildConfig
import dev.omalauncher.audio.AudioBus
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

internal class LocalEngine(
    private val models: List<LocalModel>,
) : Engine {
    override val id = models.joinToString("+") { it.id }

    @MainThread
    override fun listen(
        context: Context,
        bus: AudioBus,
        ask: Ask,
        heard: Heard,
    ): Listening = LocalListening(context.applicationContext, models, bus, ask, heard).also { it.start() }

    fun warm(
        context: Context,
        speakers: Boolean,
    ): AutoCloseable = Warm(context.applicationContext, models, speakers)
}

internal class Held {
    private val releases = ArrayList<() -> Unit>()

    private var done = false

    fun add(release: () -> Unit) {
        val now = synchronized(this) { if (done) true else false.also { releases += release } }
        if (now) release()
    }

    fun releaseAll() {
        val all = synchronized(this) { done = true; releases.toList().also { releases.clear() } }
        all.forEach { it() }
    }
}

internal class Models(
    val recognizers: Map<LocalModel, OfflineRecognizer>,
    val languageId: SpokenLanguageIdentification?,
    val voices: SpeakerEmbeddingExtractor?,
)

@WorkerThread
internal fun loadModels(
    context: Context,
    models: List<LocalModel>,
    speakers: Boolean,
    held: Held,
): Models {
    val recognizers = java.util.concurrent.ConcurrentHashMap<LocalModel, OfflineRecognizer>()
    var languageId: SpokenLanguageIdentification? = null
    var voices: SpeakerEmbeddingExtractor? = null
    val jobs = ArrayList<() -> Unit>()
    for (m in models) jobs += { recognizers[m] = m.acquire(context).also { held.add(m::release) } }
    if (models.size > 1) jobs += { languageId = LanguageId.acquire(context).also { held.add(LanguageId::release) } }
    if (speakers && Voices.ready(context)) jobs += { voices = Voices.acquire(context).also { held.add(Voices::release) } }
    val failures = java.util.Collections.synchronizedList(ArrayList<Throwable>())
    val threads = jobs.map { job -> Thread({ runCatching(job).onFailure { failures += it } }, "hearing-load").also { it.start() } }
    threads.forEach { it.join() }
    failures.firstOrNull()?.let { throw it }
    return Models(models.associateWith { recognizers.getValue(it) }, languageId, voices)
}

private class Warm(
    context: Context,
    models: List<LocalModel>,
    speakers: Boolean,
) : AutoCloseable {
    private val held = Held()

    init {
        Thread({ runCatching { loadModels(context, models, speakers, held) }.onFailure { Log.w("hearing", "warming up failed", it) } }, "hearing-warm").start()
    }

    override fun close() = held.releaseAll()
}

private class Frame(
    val at: Long,
    val samples: FloatArray,
)

private class LocalListening(
    private val context: Context,
    private val models: List<LocalModel>,
    private val bus: AudioBus,
    private val ask: Ask,
    private val heard: Heard,
) : Listening {
    private val asked = ask.languages.map { it.toLanguageTag() }

    private val senseVoiceLanguage = asked.map { Locale.forLanguageTag(it).language }.filter { LocalModel.SENSE_VOICE.knows(it) }.distinct().singleOrNull() ?: ""

    private fun nearestAsked(code: String): String? = if (code in EAST_ASIAN) asked.singleOrNull { Locale.forLanguageTag(it).language in EAST_ASIAN } else null

    private val frames = LinkedBlockingQueue<Frame>(MAX_FRAMES)

    private val main = Handler(Looper.getMainLooper())

    @Volatile private var stopping = false

    @Volatile private var cancelled = false

    @Volatile private var micError: String? = null

    @Volatile private var cutAt = 0L

    private var timeline: Timeline? = null

    override fun cut(at: Long) {
        cutAt = at
    }

    private var mic: AutoCloseable? = null

    fun start() {
        mic =
            bus.listen({ frame -> frames.offer(Frame(SystemClock.elapsedRealtime(), frame)) }, talk = !ask.turns && Tuning.MIC_MODE.int == Tuning.MIC_CALL, speech = true) { error ->
                micError = error
                stopping = true
            }
        Thread(::run, "hearing").start()
    }

    override fun stop() {
        stopping = true
        mic?.close()
        mic = null
    }

    override fun cancel() {
        cancelled = true
        stopping = true
    }

    private fun post(call: Heard.() -> Unit) = main.post { if (!cancelled) heard.call() }

    @WorkerThread
    private fun run() {
        var error: String? = null
        val held = Held()
        try {
            val loaded = loadModels(context, models, ask.speakers != null, held)
            listen(Router(loaded.recognizers, loaded.languageId, loaded.voices))
        } catch (e: Throwable) {
            Log.w(TAG, "listening failed", e)
            error = e.message ?: e.toString()
        }
        held.releaseAll()
        main.post {
            mic?.close()
            mic = null
            if (!cancelled) heard.ended(micError ?: error)
        }
    }

    private inner class Router(
        private val recognizers: Map<LocalModel, OfflineRecognizer>,
        private val languageId: SpokenLanguageIdentification?,
        val voices: SpeakerEmbeddingExtractor?,
    ) {
        var model = models.first()
            private set

        val recognizer get() = recognizers.getValue(model)

        var language: String? = asked.singleOrNull()
            private set

        @WorkerThread
        fun route(samples: FloatArray) {
            val id = languageId ?: return
            val t = SystemClock.elapsedRealtime()
            val code = LanguageId.identify(id, samples)
            val tag = asked.firstOrNull { Locale.forLanguageTag(it).language == code } ?: nearestAsked(code)
            val to = tag?.let { t2 -> models.firstOrNull { it.knows(Locale.forLanguageTag(t2).language) } }
            Log.i(TAG, "heard $code in ${SystemClock.elapsedRealtime() - t}ms: ${tag ?: "not one asked"}, ${to?.id ?: "stays with ${model.id}"}")
            if (to != null) model = to
            language = tag
        }
    }

    @WorkerThread
    private fun listen(router: Router) {
        val voices = router.voices
        val book = ask.speakers
        val diarize = if (voices != null && book != null) runCatching { Diarize.open(context, voices, book) }.onFailure { Log.w(TAG, "no speaker timeline", it) }.getOrNull() else null
        timeline = diarize?.timeline
        val vad = Vad(null, VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(model = models.first().vad(context), threshold = if (ask.turns) Tuning.TURNS_VAD.value else Tuning.VAD_THRESHOLD.value, minSilenceDuration = ask.pauseMs / 1000f, minSpeechDuration = Tuning.VAD_MIN_SPEECH_S.value, windowSize = AudioBus.FRAME, maxSpeechDuration = Tuning.VAD_MAX_SPEECH_S.value), sampleRate = AudioBus.RATE, numThreads = 1))
        try {
            var phrase = FloatArray(AudioBus.RATE * 30)
            var length = 0
            var speaking = false
            var startedAt = 0L
            var lastVoice = 0L
            var lastPartial = 0L
            var partialEvery = Tuning.PARTIAL_MS.value.toLong()
            var lastText = ""
            var background = Float.NaN
            var floor = Float.NaN
            var lastAt = 0L
            var gap = 0
            val gapFrames = (Tuning.SPLIT_GAP_MS.value / FRAME_MS).toInt().coerceAtLeast(1)
            while (!cancelled) {
                val frame = frames.poll(POLL_MS, TimeUnit.MILLISECONDS)
                if (frame == null) {
                    if (stopping) break
                    continue
                }
                val samples = frame.samples
                lastAt = frame.at
                timeline?.feed(samples, frame.at)
                vad.acceptWaveform(samples)
                if (length + samples.size > phrase.size) phrase = phrase.copyOf(phrase.size * 2)
                System.arraycopy(samples, 0, phrase, length, samples.size)
                length += samples.size
                val cut = cutAt
                if (cut != 0L) {
                    cutAt = 0L
                    if (speaking && startedAt < cut) {
                        val keep = minOf(length, ((frame.at - cut + ONSET_MS) * AudioBus.RATE / 1000).toInt().coerceAtLeast(0))
                        System.arraycopy(phrase, length - keep, phrase, 0, keep)
                        length = keep
                        startedAt = cut - ONSET_MS
                        lastText = ""
                        lastPartial = 0
                        Log.i(TAG, "phrase cut where the user spoke over the phone")
                    }
                }
                if (vad.isSpeechDetected()) {
                    if (!speaking) {
                        speaking = true
                        startedAt = frame.at - ONSET_MS
                        lastPartial = 0
                    }
                    lastVoice = frame.at
                } else if (!speaking) {
                    val level = decibels(samples)
                    background = if (background.isNaN()) level else background + (level - background) * BACKGROUND_PULL
                }
                val level = decibels(samples)
                floor = if (floor.isNaN() || level < floor) level else floor + FLOOR_RISE_DB
                if (ask.turns && speaking) {
                    gap = if (level < floor + Tuning.SPLIT_GAP_DB.value) gap + 1 else 0
                    val long = frame.at - startedAt
                    if ((gap >= gapFrames && long >= Tuning.SPLIT_AFTER_S.value * 1000) || long >= Tuning.SPLIT_MAX_S.value * 1000) {
                        val keep = minOf(length, gap * samples.size)
                        Log.i(TAG, if (gap >= gapFrames) "a long phrase ends at a short pause" else "a long phrase without a pause is cut")
                        say(router, phrase.copyOf(length - keep), startedAt, frame.at - gap * FRAME_MS.toLong(), frame.at - gap * FRAME_MS.toLong(), "", background, more = true)
                        System.arraycopy(phrase, length - keep, phrase, 0, keep)
                        length = keep
                        startedAt = frame.at
                        lastText = ""
                        lastPartial = 0
                        gap = 0
                    }
                }
                if (!speaking && length > KEEP) {
                    System.arraycopy(phrase, length - KEEP, phrase, 0, KEEP)
                    length = KEEP
                }
                if (speaking && frames.isEmpty() && SystemClock.elapsedRealtime() - lastPartial >= partialEvery) {
                    val (text, ms) = decode(router.model, router.recognizer, phrase.copyOf(length))
                    partialEvery = maxOf(Tuning.PARTIAL_MS.value.toLong(), ms * 3 / 2)
                    lastPartial = SystemClock.elapsedRealtime()
                    if (text.text.isNotBlank()) {
                        lastText = text.text
                        post { partial(text.text) }
                    }
                }
                if (!vad.empty()) {
                    while (!vad.empty()) vad.pop()
                    say(router, phrase.copyOf(length), startedAt, lastVoice, frame.at, lastText, background)
                    length = 0
                    gap = 0
                    speaking = false
                    lastText = ""
                    partialEvery = Tuning.PARTIAL_MS.value.toLong()
                }
            }
            if (cancelled || !speaking) return
            say(router, phrase.copyOf(length), startedAt, lastVoice, lastAt, lastText, background)
        } finally {
            vad.release()
            timeline = null
            diarize?.release()
        }
    }

    @WorkerThread
    private fun say(
        router: Router,
        samples: FloatArray,
        startedAt: Long,
        lastVoice: Long,
        endAt: Long,
        lastText: String,
        background: Float,
        more: Boolean = false,
    ) {
        Log.i(TAG, "loudness: speech %.0f dB, background %.0f dB".format(decibels(samples), background))
        val timeline = timeline
        if (timeline != null) {
            timeline.upTo(endAt)
            one(router, samples, startedAt, lastVoice, lastText, more, timeline, endAt)
            return
        }
        val voices = router.voices
        val window = (Tuning.TURN_WINDOW_S.value * AudioBus.RATE).toInt()
        if (ask.turns && voices != null && samples.size >= 2 * window) {
            val hop = (Tuning.TURN_HOP_S.value * AudioBus.RATE).toInt()
            val prints = (0..(samples.size - window) / hop).map { k -> Voices.print(voices, samples.copyOfRange(k * hop, k * hop + window)) }
            val turns = Turns.split(prints, hop, window, samples.size, (Tuning.TURN_MIN_S.value * AudioBus.RATE).toInt(), Tuning.TURN_SPLIT.value)
            if (turns.size > 1) {
                Log.i(TAG, "split into ${turns.size} turns where the voice changes")
                for ((i, turn) in turns.withIndex()) {
                    val last = i == turns.lastIndex
                    one(router, samples.copyOfRange(turn.first, turn.last + 1), startedAt + turn.first * 1000L / AudioBus.RATE, if (last) lastVoice else SystemClock.elapsedRealtime(), "", more && last)
                }
                return
            }
        }
        one(router, samples, startedAt, lastVoice, lastText, more)
    }

    @WorkerThread
    private fun one(
        router: Router,
        samples: FloatArray,
        startedAt: Long,
        lastVoice: Long,
        lastText: String,
        more: Boolean = false,
        timeline: Timeline? = null,
        endAt: Long = 0L,
    ) {
        router.route(samples)
        val (result, _) = decode(router.model, router.recognizer, samples)
        val text = result.text.ifBlank { lastText }.trim()
        if (!text.any(Char::isLetterOrDigit)) return
        val language = router.language ?: result.language?.let { l -> asked.firstOrNull { Locale.forLanguageTag(it).language == l } ?: l } ?: Scripts.languageOf(text, asked)
        val startAt = endAt - samples.size * 1000L / AudioBus.RATE
        val parts = timeline?.parts(result.tokens, result.times, startAt).orEmpty()
        val speaker =
            if (timeline != null) {
                timeline.dominant(startAt, endAt).also { Log.i(TAG, "voice ${it ?: "?"} by the timeline, ${parts.size} parts" + if (BuildConfig.DEBUG) ": " + parts.joinToString(" | ") { p -> "${p.speaker ?: "?"}: ${p.text}" } else "") }
            } else {
                router.voices?.let { Voices.print(it, samples) }?.let { ask.speakers?.who(it, long = samples.size >= Tuning.VOICE_NEW_S.value * AudioBus.RATE) }
                    .also { s -> ask.speakers?.let { Log.i(TAG, "voice ${s ?: "?"}: closest known one %.2f alike, ${it.size} known".format(it.lastScore)) } }
            }
        val phrase = Phrase(text, language, startedAt, SystemClock.elapsedRealtime() - lastVoice, speaker, more, parts)
        post { phrase(phrase) }
    }

    private class Result(
        val text: String,
        val language: String?,
        val tokens: Array<String>,
        val times: FloatArray,
    )

    @WorkerThread
    private fun decode(
        model: LocalModel,
        recognizer: OfflineRecognizer,
        samples: FloatArray,
    ): Pair<Result, Long> {
        val t = SystemClock.elapsedRealtime()
        if (model == LocalModel.SENSE_VOICE) {
            val config = recognizer.config
            val sense = config.modelConfig.senseVoice
            if (sense.language != senseVoiceLanguage) recognizer.setConfig(config.copy(modelConfig = config.modelConfig.copy(senseVoice = sense.copy(language = senseVoiceLanguage))))
        }
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, AudioBus.RATE)
            recognizer.decode(stream)
            val r = recognizer.getResult(stream)
            val ms = SystemClock.elapsedRealtime() - t
            val audio = samples.size * 1000L / AudioBus.RATE
            val said = if (BuildConfig.DEBUG) ": ${r.text}" else ", ${r.text.length} chars"
            Log.i(TAG, "${model.id} decoded ${audio}ms in ${ms}ms, language ${r.lang.ifEmpty { "?" }}$said")
            return Result(Scripts.fillUnknown(r.text.trim()), LANGUAGE.find(r.lang)?.groupValues?.get(1), r.tokens, r.timestamps) to ms
        } finally {
            stream.release()
        }
    }

    private fun decibels(samples: FloatArray): Float {
        var sum = 0.0
        for (x in samples) sum += x * x
        return (10 * kotlin.math.log10(sum / samples.size.coerceAtLeast(1) + 1e-10)).toFloat()
    }

    companion object {
        private const val TAG = "hearing"

        private const val BACKGROUND_PULL = 0.05f

        private const val FLOOR_RISE_DB = 0.02f

        private const val POLL_MS = 100L

        private const val ONSET_MS = 250L

        private const val FRAME_MS = AudioBus.FRAME * 1000 / AudioBus.RATE

        private const val KEEP = AudioBus.RATE / 2

        private const val MAX_FRAMES = AudioBus.RATE * 60 / AudioBus.FRAME

        private val LANGUAGE = Regex("^<\\|([a-z]{2,3})\\|>$")

        private val EAST_ASIAN = setOf("zh", "yue", "ja", "ko", "vi", "th", "lo", "km", "my", "mn", "bo")
    }
}

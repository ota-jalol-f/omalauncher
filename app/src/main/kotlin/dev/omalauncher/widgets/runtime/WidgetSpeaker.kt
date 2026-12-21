package dev.omalauncher.widgets.runtime

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.MainThread
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import dev.omalauncher.audio.AudioBus
import dev.omalauncher.audio.BargeIn
import dev.omalauncher.hearing.LocalModel
import dev.omalauncher.hearing.Tuning
import dev.omalauncher.voice.Speaker
import dev.omalauncher.widgets.lang.Lst
import dev.omalauncher.widgets.lang.Null
import dev.omalauncher.widgets.lang.Num
import dev.omalauncher.widgets.lang.Obj
import dev.omalauncher.widgets.lang.Str
import dev.omalauncher.widgets.lang.Value
import dev.omalauncher.widgets.lang.bool
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart

@MainThread
class WidgetSpeaker(
    private val context: Context,
    private val bus: AudioBus,
) {
    private val speaker = Speaker(context)

    private var languages by mutableStateOf(emptyList<String>())

    private val phone = PhoneVoice(context)

    private val speaking get() = speaker.speaking || phone.speaking

    private val main = Handler(Looper.getMainLooper())

    @Volatile private var askedAt = 0L

    private var wordsAtAsk = 0

    @Volatile private var startedAt = 0L

    private var quietAt = 0L

    private var wasSpeaking = false

    private var startedInMs by mutableStateOf<Long?>(null)

    private var spokeMs by mutableStateOf<Long?>(null)

    init {
        MainScope().launch { snapshotFlow { speaking to speaker.words + phone.words }.collect { (speaking, words) -> follow(speaking, words) } }
        MainScope().launch { snapshotFlow { speaker.ready }.collect { ready -> languages = if (ready) speaker.languages() else emptyList() } }
    }

    private fun follow(
        speaking: Boolean,
        words: Int,
    ) {
        val now = SystemClock.elapsedRealtime()
        if (speaking && words > wordsAtAsk && startedAt <= askedAt) {
            startedAt = now
            startedInMs = now - askedAt
        }
        if (wasSpeaking && !speaking) {
            if (now - stoppedAt < STALE_LOG_MS) Log.i(TAG, "stopped speaking ${now - stoppedAt}ms after it was stopped")
            quietAt = now
            if (startedAt > askedAt) spokeMs = now - startedAt
            main.postDelayed(stopWatching, Tuning.ECHO_MS.value.toLong())
        }
        wasSpeaking = speaking
    }

    private var watching: AutoCloseable? = null

    private var interrupted = false

    private var owner by mutableStateOf<Any?>(null)

    fun updates(owner: Any): Flow<Value> =
        snapshotFlow { value(owner) }
            .onStart { speaker.warmUp() }
            .onCompletion { stop(owner) }

    fun speak(
        owner: Any,
        text: String,
        language: String?,
        rate: Float?,
        voice: String?,
        throughPhone: Boolean,
    ) {
        val settle = stoppedAt + Tuning.SPEAK_SETTLE_MS.value.toLong() - SystemClock.elapsedRealtime()
        if (settle > 0) {
            lateinit var later: Runnable
            later =
                Runnable {
                    afterSettle.remove(later)
                    speak(owner, text, language, rate, voice, throughPhone)
                }
            afterSettle[later] = owner
            main.postDelayed(later, settle)
            return
        }
        if (this.owner !== owner) stopNow()
        this.owner = owner
        if (!speaking) {
            askedAt = SystemClock.elapsedRealtime()
            wordsAtAsk = speaker.words + phone.words
        }
        interrupted = false
        dev.omalauncher.linux.DebugLog.words(TAG) { "says in ${language ?: "the phone's language"} at ${rate ?: 1f}×${if (throughPhone && phone.headphones) " from the phone, headphones on" else ""}: $text" }
        if (throughPhone && phone.headphones) {
            phone.speak(text, language, rate ?: 1f)
        } else {
            speaker.use(language, voice, rate ?: 1f)
            speaker.speak(text)
        }
        if (speaking) watch()
    }

    private fun watch() {
        main.removeCallbacks(stopWatching)
        if (watching != null || !bus.hearingSpeech) return
        val voice = BargeIn(LocalModel.ALL.firstOrNull { it.ready(context) }?.vad(context))
        Log.i(TAG, "listening for a voice over the phone${if (voice.listensForSpeech) " with Silero" else ", by loudness alone"}")
        var loudest = -100.0
        var frames = 0
        val mic =
            bus.listen({ frame ->
                val began = startedAt
                voice.learning = began <= askedAt || SystemClock.elapsedRealtime() - began < Tuning.BARGE_ECHO_LEARN_MS.value
                val spoke = voice.add(frame)
                loudest = maxOf(loudest, voice.level)
                if (++frames % LOG_FRAMES == 0) {
                    Log.i(TAG, "while speaking: loudest ${loudest.toInt()} dB over a floor of ${voice.floor.toInt()} dB, hearing itself at ${voice.echo.toInt()} dB")
                    loudest = -100.0
                }
                if (spoke) main.post(::interrupt)
            }, talk = Tuning.MIC_MODE.int != Tuning.MIC_PLAIN) {}
        watching =
            AutoCloseable {
                mic.close()
                voice.close()
            }
    }

    private val stopWatching =
        Runnable {
            watching?.close()
            watching = null
        }

    private fun interrupt() {
        if (!speaking) return
        Log.i(TAG, "the user spoke over the phone: it stops")
        onSpokenOver?.invoke(SystemClock.elapsedRealtime() - Tuning.BARGE_HOLD_FRAMES.int * FRAME_MS - SPOKE_OVER_LEAD_MS)
        interrupted = true
        stopNow()
    }

    private var stoppedAt = 0L

    private fun stopNow() {
        if (speaking) stoppedAt = SystemClock.elapsedRealtime()
        speaker.stop()
        phone.stop()
    }

    var onSpokenOver: ((at: Long) -> Unit)? = null

    fun spokeSince(since: Long) = !interrupted && since >= askedAt && (speaking || since <= quietAt + Tuning.ECHO_MS.value.toLong())

    private val afterSettle = HashMap<Runnable, Any>()

    fun stop(owner: Any) {
        afterSettle.filterValues { it === owner }.keys.forEach {
            main.removeCallbacks(it)
            afterSettle.remove(it)
        }
        if (this.owner !== owner) return
        stopNow()
        this.owner = null
    }

    private fun value(owner: Any): Value {
        val mine = this.owner === owner
        return Obj(
            mapOf(
                "available" to bool(speaker.problem == null || speaker.ready),
                "speaking" to bool(mine && speaking),
                "headphones" to bool(phone.headphones),
                "languages" to Lst(languages.map(::Str)),
                "error" to (speaker.problem?.takeIf { mine }?.let(::Str) ?: Null),
                "startMs" to (startedInMs?.takeIf { mine }?.let { Num(it.toDouble()) } ?: Null),
                "ms" to (spokeMs?.takeIf { mine }?.let { Num(it.toDouble()) } ?: Null),
            ),
        )
    }

    private companion object {
        const val LOG_FRAMES = 31

        const val FRAME_MS = 32L

        const val SPOKE_OVER_LEAD_MS = 150L

        const val STALE_LOG_MS = 2000L

        const val TAG = "speaker"
    }
}

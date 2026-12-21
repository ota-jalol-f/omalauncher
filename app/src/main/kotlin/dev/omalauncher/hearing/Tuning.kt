package dev.omalauncher.hearing

import java.io.File
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

object Tuning {
    class Knob internal constructor(
        val key: String,
        val default: Float,
        val about: String,
    ) {
        val value: Float get() = values[key] ?: default

        val int: Int get() = value.toInt()
    }

    private val knobs = LinkedHashMap<String, Knob>()

    private val values = ConcurrentHashMap<String, Float>()

    private var file: File? = null

    private fun knob(
        key: String,
        default: Float,
        about: String,
    ) = Knob(key, default, about).also { knobs[key] = it }

    const val MIC_CALL = 0

    const val MIC_PLAIN = 1

    const val MIC_SWITCH = 2

    val MIC_MODE = knob("mic.mode", 0f, "0: call mode with echo cancelling while dictating, 1: plain mode always, 2: plain mode, call mode only while the phone speaks")

    val MIC_SOURCE = knob("mic.source", 1f, "plain mode's microphone: 0 voice recognition, 1 camcorder, 2 mic, 3 unprocessed where the phone offers it; voice recognition where the one asked for doesn't open")

    val MIC_GAIN = knob("mic.gain", 1f, "multiplies every mic sample, clipped to 1")

    val VAD_THRESHOLD = knob("vad.threshold", 0.5f, "Silero speech probability that starts a phrase")

    val TURNS_VAD = knob("turns.vad", 0.6f, "Silero speech probability that starts a phrase when listening to people around")

    val VAD_MIN_SPEECH_S = knob("vad.min_speech", 0.3f, "shortest speech in seconds that counts as a phrase")

    val VAD_MAX_SPEECH_S = knob("vad.max_speech", 20f, "longest phrase in seconds before it is cut")

    val PARTIAL_MS = knob("partial.ms", 300f, "shortest time between partial results")

    val VOICE_NEW_S = knob("voices.new_s", 2f, "shortest phrase in seconds that may start a new voice")

    val VOICE_SAME = knob("voices.same", SpeakerBook.SAME, "cosine at which a long phrase is a known voice")

    val VOICE_SURE = knob("voices.sure", SpeakerBook.SURE, "cosine at which a long phrase also teaches its voice")

    val VOICE_LOOSER = knob("voices.looser", SpeakerBook.LOOSER, "short phrases match at voices.same times this")

    val ECHO_MS = knob("echo.ms", 700f, "after the phone stops speaking, phrases that began this soon are its echo when nothing cancels it")

    val SPEAK_SETTLE_MS = knob("speak.settle_ms", 300f, "after speech is cut off, how long the next speak(...) waits for the cut-off one to finish reporting")

    val BARGE_THRESHOLD = knob("barge.threshold", 0.6f, "Silero speech probability for talking over the phone")

    val BARGE_MARGIN_DB = knob("barge.margin_db", 15f, "how far above the noise floor a voice over the phone must be")

    val BARGE_QUIETEST_DB = knob("barge.quietest_db", -38f, "the quietest voice that can talk over the phone")

    val BARGE_MIN_SPEECH_S = knob("barge.min_speech", 0.25f, "seconds of speech Silero needs before it calls a voice over the phone speech")

    val BARGE_SILERO = knob("barge.silero", 1f, "1: a voice over the phone must also be speech to Silero, 0: loudness alone")

    val BARGE_LOG = knob("barge.log", 0f, "1: log every 32 ms frame the phone hears while it speaks")

    val LOG_ALL = knob("log.all", 1f, "1: log what is heard, translated, asked and said, and keep the log in files for adb (log method); 0: neither")

    val BARGE_HOLD_FRAMES = knob("barge.hold_frames", 12f, "32 ms frames of voice before the phone stops")

    val SPLIT_MAX_S = knob("split.max_s", 20f, "when listening to people around, the longest phrase in seconds; one this long without a pause is cut")

    val SPLIT_AFTER_S = knob("split.after_s", 5f, "when listening to people around, seconds of speech after which a phrase ends at the next short pause")

    val SPLIT_GAP_MS = knob("split.gap_ms", 120f, "the shortest pause that ends such a long phrase")

    val SPLIT_GAP_DB = knob("split.gap_db", 8f, "how close to the room's background a pause in such a phrase is")

    val TURN_WINDOW_S = knob("turns.window_s", 1.5f, "seconds of a phrase each voice print covers when it's split where the voice changes")

    val TURN_HOP_S = knob("turns.hop_s", 0.5f, "seconds between those voice prints")

    val TURN_SPLIT = knob("turns.split", 0.45f, "cosine below which a voice print belongs to someone else, starting a new turn")

    val TURN_MIN_S = knob("turns.min_s", 0.8f, "shortest turn in seconds; shorter ones join the turn before")

    val TIMELINE_WINDOW_S = knob("timeline.window_s", 5f, "seconds of sound each pass of the speaker timeline looks at, when its model is downloaded")

    val TIMELINE_HOP_S = knob("timeline.hop_s", 1f, "seconds between passes of the speaker timeline")

    val TIMELINE_MIN_S = knob("timeline.min_s", 0.4f, "seconds a speaker must talk in one pass to be named")

    val TIMELINE_NEW_S = knob("timeline.new_s", 1.5f, "seconds a speaker must talk in one pass to become a new voice")

    val TIMELINE_CLUSTER = knob("timeline.cluster", 0.5f, "how far apart two voices in one pass must be to count as two speakers")

    val BARGE_ECHO_LEARN_MS = knob("barge.echo_learn_ms", 600f, "how long, once the phone starts speaking, it measures how loud it hears itself")

    val BARGE_ECHO_MARGIN_DB = knob("barge.echo_margin_db", 6f, "how far above the phone's own voice, as the microphone hears it, a voice over the phone must be")

    @Synchronized
    fun load(file: File) {
        this.file = file
        values.clear()
        if (!file.exists()) return
        val p = Properties().apply { file.inputStream().use(::load) }
        for (key in p.stringPropertyNames()) {
            val v = p.getProperty(key).toFloatOrNull() ?: continue
            if (key in knobs) values[key] = v
        }
    }

    @Synchronized
    fun set(
        key: String,
        value: String?,
    ): String {
        val knob = knobs[key] ?: throw IllegalArgumentException("no knob $key; known: ${knobs.keys.joinToString()}")
        if (value == null) {
            values.remove(key)
        } else {
            values[key] = value.toFloatOrNull() ?: throw IllegalArgumentException("$key needs a number, not $value")
        }
        save()
        return line(knob)
    }

    @Synchronized
    fun reset() {
        values.clear()
        save()
    }

    fun describe() = knobs.values.joinToString("\n", transform = ::line)

    private fun line(k: Knob) = "${k.key}=${fmt(k.value)}${if (values.containsKey(k.key)) " (default ${fmt(k.default)})" else ""}  # ${k.about}"

    private fun fmt(v: Float) = if (v == v.toInt().toFloat()) v.toInt().toString() else v.toString()

    private fun save() {
        val f = file ?: return
        val p = Properties()
        for ((k, v) in values) p.setProperty(k, v.toString())
        f.outputStream().use { p.store(it, null) }
    }
}

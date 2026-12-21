package dev.omalauncher.audio

import androidx.annotation.WorkerThread
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import android.util.Log
import dev.omalauncher.hearing.Tuning
import kotlin.math.log10

class BargeIn(
    silero: String?,
) : AutoCloseable {
    private val vad = silero?.let { Vad(null, VadModelConfig(sileroVadModelConfig = SileroVadModelConfig(model = it, threshold = Tuning.BARGE_THRESHOLD.value, minSilenceDuration = 0.2f, minSpeechDuration = Tuning.BARGE_MIN_SPEECH_S.value, windowSize = AudioBus.FRAME), sampleRate = AudioBus.RATE, numThreads = 1)) }

    var level = -100.0
        private set

    var floor = 0.0
        private set

    var echo = -100.0
        private set

    @Volatile var learning = false

    private var frames = 0

    private var run = 0

    private var fired = false

    private var closed = false

    val listensForSpeech get() = vad != null

    @WorkerThread
    @Synchronized
    fun add(frame: FloatArray): Boolean {
        if (closed) return false
        var sum = 0.0
        for (x in frame) sum += x * x
        level = 10 * log10(maxOf(sum / maxOf(frame.size, 1), 1e-12))
        floor = if (frames == 0 || level < floor) level else floor + RISE_DB
        if (++frames <= LEARN_FRAMES) return false
        if (learning) {
            echo = maxOf(echo, level)
            return false
        }
        val silero =
            vad?.let {
                it.acceptWaveform(frame)
                val heard = it.isSpeechDetected()
                while (!it.empty()) it.pop()
                heard
            }
        val speech = silero ?: true
        val loud = level >= maxOf(maxOf(floor, LOWEST_FLOOR_DB) + Tuning.BARGE_MARGIN_DB.value, Tuning.BARGE_QUIETEST_DB.value.toDouble(), echo + Tuning.BARGE_ECHO_MARGIN_DB.value)
        run = if ((speech || Tuning.BARGE_SILERO.int == 0) && loud) run + 1 else 0
        if (Tuning.BARGE_LOG.int == 1) Log.i(TAG, "frame %.0f dB, floor %.0f dB, echo %.0f dB, silero ${silero ?: "-"}, loud $loud, run $run".format(level, floor, echo))
        if (run == 0) fired = false
        if (run < Tuning.BARGE_HOLD_FRAMES.int || fired) return false
        fired = true
        return true
    }

    @Synchronized
    override fun close() {
        closed = true
        vad?.release()
    }

    companion object {
        private const val TAG = "bargein"

        const val LOWEST_FLOOR_DB = -65.0

        const val LEARN_FRAMES = 8

        const val RISE_DB = 0.05
    }
}

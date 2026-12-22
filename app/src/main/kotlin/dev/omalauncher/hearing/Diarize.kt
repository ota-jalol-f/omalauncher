package dev.omalauncher.hearing

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.WorkerThread
import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import dev.omalauncher.audio.AudioBus
import dev.omalauncher.voice.ModelFiles
import dev.omalauncher.voice.ModelFiles.Part
import java.io.File

internal object Diarize {
    private const val TAG = "hearing"

    const val NAME = "pyannote speaker timeline"

    private const val FILE = "pyannote-segmentation-3.0.int8.onnx"

    private const val LOG_EVERY = 30

    val files =
        ModelFiles(
            "speaker-segmentation",
            "speaker-segmentation",
            listOf(Part(FILE, "https://huggingface.co/csukuangfj/sherpa-onnx-pyannote-segmentation-3-0/resolve/9403a6902bb58e3d5ae8c7e77c3422de279db2e0/model.int8.onnx", 1_540_506, "d582f4b4c6b48205de7e0643c57df0df5615a3c176189be3fc461e9d18827b5d")),
            "speaker-segmentation",
        )

    class Open(
        val timeline: Timeline,
        private val diarization: OfflineSpeakerDiarization,
    ) {
        fun release() = diarization.release()
    }

    @WorkerThread
    fun open(
        context: Context,
        voices: SpeakerEmbeddingExtractor,
        book: SpeakerBook,
    ): Open? {
        if (!files.used(context)) return null
        val diarization =
            OfflineSpeakerDiarization(
                null,
                OfflineSpeakerDiarizationConfig(
                    segmentation = OfflineSpeakerSegmentationModelConfig(pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(model = File(files.dir(context), FILE).path), numThreads = 1),
                    embedding = SpeakerEmbeddingExtractorConfig(model = Voices.path(context), numThreads = 1),
                    clustering = FastClusteringConfig(numClusters = -1, threshold = Tuning.TIMELINE_CLUSTER.value),
                    minDurationOn = 0.2f,
                    minDurationOff = 0.3f,
                ),
            )
        var passes = 0
        var spentMs = 0L
        val timeline =
            Timeline((Tuning.TIMELINE_WINDOW_S.value * AudioBus.RATE).toInt(), (Tuning.TIMELINE_HOP_S.value * AudioBus.RATE).toInt()) { x ->
                if (x.isEmpty()) return@Timeline emptyList()
                val t = SystemClock.elapsedRealtime()
                val segments = diarization.process(x)
                val out = ArrayList<Timeline.Local>()
                for ((_, mine) in segments.groupBy { it.speaker }) {
                    val seconds = mine.sumOf { (it.end - it.start).toDouble() }.toFloat()
                    if (seconds < Tuning.TIMELINE_MIN_S.value) continue
                    val audio = FloatArray(mine.sumOf { seg -> span(seg.start, seg.end, x.size).let { it.last - it.first + 1 } })
                    var at = 0
                    for (seg in mine) {
                        val r = span(seg.start, seg.end, x.size)
                        System.arraycopy(x, r.first, audio, at, r.last - r.first + 1)
                        at += r.last - r.first + 1
                    }
                    val name = Voices.print(voices, audio)?.let { book.who(it, long = seconds >= Tuning.TIMELINE_NEW_S.value) } ?: continue
                    for (seg in mine) out += Timeline.Local(seg.start, seg.end, name)
                }
                spentMs += SystemClock.elapsedRealtime() - t
                if (++passes == LOG_EVERY) {
                    Log.i(TAG, "speaker timeline: $LOG_EVERY passes in $spentMs ms, ${book.size} voices")
                    passes = 0
                    spentMs = 0
                }
                out
            }
        return Open(timeline, diarization)
    }

    private fun span(
        start: Float,
        end: Float,
        size: Int,
    ): IntRange {
        val a = (start * AudioBus.RATE).toInt().coerceIn(0, size - 1)
        val b = (end * AudioBus.RATE).toInt().coerceIn(a + 1, size)
        return a until b
    }
}

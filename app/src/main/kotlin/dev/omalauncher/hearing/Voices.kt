package dev.omalauncher.hearing

import android.content.Context
import androidx.annotation.WorkerThread
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import dev.omalauncher.audio.AudioBus
import dev.omalauncher.voice.ModelFiles
import dev.omalauncher.voice.ModelFiles.Part
import java.io.File

internal object Voices {
    const val ID = "voices"

    const val NAME = "CAM++ voice prints"

    private const val FILE = "campplus_sv_zh_en_16k-common_advanced.onnx"

    val files =
        ModelFiles(
            ID,
            ID,
            listOf(
                Part(FILE, "https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx", 28_281_165, "53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b"),
            ),
            pref = ID,
        )

    fun ready(context: Context) = files.used(context)

    fun path(context: Context): String = File(files.dir(context), FILE).path

    @WorkerThread
    fun acquire(context: Context): SpeakerEmbeddingExtractor =
        Loaded.acquire(ID, { SpeakerEmbeddingExtractor(null, SpeakerEmbeddingExtractorConfig(model = path(context), numThreads = 2)) }, SpeakerEmbeddingExtractor::release)

    fun release() = Loaded.release(ID)

    @WorkerThread
    fun print(
        extractor: SpeakerEmbeddingExtractor,
        samples: FloatArray,
    ): FloatArray? {
        val stream = extractor.createStream()
        try {
            stream.acceptWaveform(samples, AudioBus.RATE)
            stream.inputFinished()
            return if (extractor.isReady(stream)) extractor.compute(stream) else null
        } finally {
            stream.release()
        }
    }
}

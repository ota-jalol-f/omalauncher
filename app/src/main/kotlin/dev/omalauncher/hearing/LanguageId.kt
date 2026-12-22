package dev.omalauncher.hearing

import android.content.Context
import androidx.annotation.WorkerThread
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentification
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentificationConfig
import com.k2fsa.sherpa.onnx.SpokenLanguageIdentificationWhisperConfig
import dev.omalauncher.audio.AudioBus
import dev.omalauncher.voice.ModelFiles
import dev.omalauncher.voice.ModelFiles.Part
import java.io.File

internal object LanguageId {
    const val ID = "language-id"

    const val NAME = "Whisper tiny"

    private const val HF = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/65176e2deb88badc814a94058666cadccc29b61c"

    val files =
        ModelFiles(
            ID,
            ID,
            listOf(
                Part("tiny-encoder.int8.onnx", "$HF/tiny-encoder.int8.onnx", 12_937_772, "d24fb083ae3b1041fc24e97971d60e280c9342201fbb67b0ab428a8b4a51a434"),
                Part("tiny-decoder.int8.onnx", "$HF/tiny-decoder.int8.onnx", 89_855_401, "d2fece8dd42771f1df975c6c0445770d0c292bf7547c2cae04a6c0cc57540925"),
            ),
            pref = ID,
        )

    fun ready(context: Context) = files.used(context)

    @WorkerThread
    fun acquire(context: Context): SpokenLanguageIdentification =
        Loaded.acquire(ID, {
            val dir = files.dir(context)
            SpokenLanguageIdentification(null, SpokenLanguageIdentificationConfig(whisper = SpokenLanguageIdentificationWhisperConfig(encoder = File(dir, "tiny-encoder.int8.onnx").path, decoder = File(dir, "tiny-decoder.int8.onnx").path), numThreads = 2))
        }, SpokenLanguageIdentification::release)

    fun release() = Loaded.release(ID)

    @WorkerThread
    fun identify(
        id: SpokenLanguageIdentification,
        samples: FloatArray,
    ): String {
        val stream = id.createStream()
        try {
            stream.acceptWaveform(samples, AudioBus.RATE)
            return id.compute(stream)
        } finally {
            stream.release()
        }
    }
}

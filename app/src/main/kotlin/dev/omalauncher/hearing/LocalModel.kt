package dev.omalauncher.hearing

import android.content.Context
import androidx.annotation.WorkerThread
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineDolphinModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineOmnilingualAsrCtcModelConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import dev.omalauncher.voice.ModelFiles
import dev.omalauncher.voice.ModelFiles.Part
import dev.omalauncher.voice.ParakeetModel
import java.io.File

internal class LocalModel(
    val id: String,
    val name: String,
    val files: ModelFiles,
    val languages: Set<String>?,
    private val folder: String,
    private val vad: String,
    private val config: (dir: File, threads: Int) -> OfflineModelConfig,
) {
    fun model(
        context: Context,
        threads: Int,
    ) = config(File(files.dir(context), folder), threads)

    fun vad(context: Context) = File(files.dir(context), vad).path

    fun ready(context: Context) = files.used(context)

    fun knows(language: String) = languages?.contains(language) ?: true

    @WorkerThread
    fun acquire(context: Context): OfflineRecognizer = Loaded.acquire(id, { OfflineRecognizer(null, OfflineRecognizerConfig(modelConfig = model(context, THREADS))) }, OfflineRecognizer::release)

    fun release() = Loaded.release(id)

    companion object {
        private const val THREADS = 4

        private const val SILERO_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"

        private const val SILERO_SHA = "9e2449e1087496d8d4caba907f23e0bd3f78d91fa552479bb9c23ac09cbb1fd6"

        private const val SILERO_SIZE = 643_854L

        val PARAKEET =
            LocalModel(
                "parakeet",
                "Parakeet",
                ParakeetModel.files,
                setOf("bg", "hr", "cs", "da", "nl", "en", "et", "fi", "fr", "de", "el", "hu", "it", "lv", "lt", "mt", "pl", "pt", "ro", "sk", "sl", "es", "sv", "ru", "uk"),
                ParakeetModel.MODEL,
                ParakeetModel.VAD,
            ) { dir, threads ->
                OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(encoder = "$dir/encoder.int8.onnx", decoder = "$dir/decoder.int8.onnx", joiner = "$dir/joiner.int8.onnx"),
                    tokens = "$dir/tokens.txt",
                    modelType = "nemo_transducer",
                    numThreads = threads,
                )
            }

        private const val GIGAAM_DIR = "giga-am-v4-ru-en-2026-11-28"

        private const val GIGAAM_HF = "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-transducer-punct-giga-am-v4-ru-en-2026-11-28/resolve/963201ca6ea635f0c37efa8b1d1ab62f9b47cdb1"

        val GIGAAM =
            LocalModel(
                "gigaam",
                "GigaAM v4",
                ModelFiles(
                    "gigaam",
                    "gigaam",
                    listOf(
                        Part("$GIGAAM_DIR/encoder.int8.onnx", "$GIGAAM_HF/encoder.int8.onnx", 240_077_125, "fb46dc31e87e4984dae9a2505dceb2cb9bf7b45dc12992dd09425dc0a773ce9d"),
                        Part("$GIGAAM_DIR/decoder.onnx", "$GIGAAM_HF/decoder.onnx", 4_600_143, "af4b2b18119edd8886f7f1707e425fdf6d33b04fecee10694946c097b75073d2"),
                        Part("$GIGAAM_DIR/joiner.onnx", "$GIGAAM_HF/joiner.onnx", 2_712_927, "5dd00da87105cefba92ee239a04d6e1fdb8b22c3e8240223aa435da732828aee"),
                        Part("$GIGAAM_DIR/tokens.txt", "$GIGAAM_HF/tokens.txt", 9_982, "4af4f59269ff664ea6a55838b12fa0cb5e07bd5e019202b4d38b3fbc9275e923"),
                        Part(ParakeetModel.VAD, SILERO_URL, SILERO_SIZE, SILERO_SHA),
                    ),
                    pref = "gigaam",
                ),
                setOf("ru"),
                GIGAAM_DIR,
                ParakeetModel.VAD,
            ) { dir, threads ->
                OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(encoder = "$dir/encoder.int8.onnx", decoder = "$dir/decoder.onnx", joiner = "$dir/joiner.onnx"),
                    tokens = "$dir/tokens.txt",
                    modelType = "nemo_transducer",
                    numThreads = threads,
                )
            }

        private const val SENSE_VOICE_DIR = "sense-voice-2024-07-17-int8"

        private const val SENSE_VOICE_HF = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17/resolve/2365baeacb507f821a0c8120fcee3d484dba7a07"

        val SENSE_VOICE =
            LocalModel(
                "sensevoice",
                "SenseVoice",
                ModelFiles(
                    "sensevoice",
                    "sensevoice",
                    listOf(
                        Part("$SENSE_VOICE_DIR/model.int8.onnx", "$SENSE_VOICE_HF/model.int8.onnx", 239_233_841, "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51"),
                        Part("$SENSE_VOICE_DIR/tokens.txt", "$SENSE_VOICE_HF/tokens.txt", 315_894, "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc"),
                        Part(ParakeetModel.VAD, SILERO_URL, SILERO_SIZE, SILERO_SHA),
                    ),
                    pref = "sensevoice",
                ),
                setOf("zh", "yue", "en", "ja", "ko"),
                SENSE_VOICE_DIR,
                ParakeetModel.VAD,
            ) { dir, threads ->
                OfflineModelConfig(
                    senseVoice = OfflineSenseVoiceModelConfig(model = "$dir/model.int8.onnx", language = "", useInverseTextNormalization = true),
                    tokens = "$dir/tokens.txt",
                    numThreads = threads,
                )
            }

        private fun single(
            id: String,
            repo: String,
            commit: String,
            model: Pair<Long, String>,
            tokens: Pair<Long, String>,
        ): ModelFiles {
            val hf = "https://huggingface.co/csukuangfj/$repo/resolve/$commit"
            return ModelFiles(
                id,
                id,
                listOf(
                    Part("$id/model.int8.onnx", "$hf/model.int8.onnx", model.first, model.second),
                    Part("$id/tokens.txt", "$hf/tokens.txt", tokens.first, tokens.second),
                    Part(ParakeetModel.VAD, SILERO_URL, SILERO_SIZE, SILERO_SHA),
                ),
                pref = id,
            )
        }

        val DOLPHIN =
            LocalModel(
                "dolphin",
                "Dolphin small",
                single(
                    "dolphin",
                    "sherpa-onnx-dolphin-small-ctc-multi-lang-int8-2025-04-02",
                    "c8b6689509acfcd744c04e5e169164f9ac4cae32",
                    249_658_954L to "c1afcb9265de0ebd853eb8f570b371f399a6f9b2b9af9a3cb17c2e509171e697",
                    504_662L to "c3788261a51df1899ea4b210b552cd42139204de72c0ad60f6cebb199078872e",
                ),
                setOf("zh", "ja", "th", "ru", "ko", "id", "vi", "yue", "hi", "ur", "ms", "uz", "ar", "fa", "bn", "ta", "te", "ug", "gu", "my", "tl", "fil", "kk", "or", "ne", "mn", "km", "jv", "lo", "si", "ps", "pa", "kab", "ba", "ks", "tg", "su", "mr", "ky", "az"),
                "dolphin",
                ParakeetModel.VAD,
            ) { dir, threads -> OfflineModelConfig(dolphin = OfflineDolphinModelConfig(model = "$dir/model.int8.onnx"), tokens = "$dir/tokens.txt", numThreads = threads) }

        val OMNILINGUAL =
            LocalModel(
                "omnilingual",
                "Omnilingual 300M",
                single(
                    "omnilingual",
                    "sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-int8-2025-11-12",
                    "6abf1ece20cd2308bdb7d13cd78ec1c44fa4c094",
                    365_352_120L to "e7c4e54ee4c4c47829cc6667d5d00ed8ea7bef1dcfeef0fce766f77752a2726c",
                    86_423L to "a7a044c52cb29cbe8b0dc1953e92cefd4ca16b0ed968177b6beab21f9a7d0b31",
                ),
                null,
                "omnilingual",
                ParakeetModel.VAD,
            ) { dir, threads -> OfflineModelConfig(omnilingual = OfflineOmnilingualAsrCtcModelConfig(model = "$dir/model.int8.onnx"), tokens = "$dir/tokens.txt", numThreads = threads) }

        val ALL = listOf(GIGAAM, PARAKEET, SENSE_VOICE, DOLPHIN, OMNILINGUAL)

        fun cover(
            ready: List<LocalModel>,
            asked: List<String>,
            canTellApart: Boolean,
        ): List<LocalModel>? {
            val best = asked.map { l -> ready.firstOrNull { it.knows(l) } ?: return null }.distinct()
            if (best.size == 1 || canTellApart) return best
            return ready.firstOrNull { m -> asked.all(m::knows) }?.let(::listOf)
        }
    }
}

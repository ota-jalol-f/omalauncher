package dev.omalauncher.translation

import android.util.Log

internal object Native {
    val loaded: Boolean =
        runCatching { System.loadLibrary("omatranslate") }
            .onFailure { Log.i("translation", "no offline translation in this build: ${it.message}") }
            .isSuccess

    external fun load(
        model: String,
        vocabulary: String,
        targetVocabulary: String?,
        shortlist: String,
    ): Long

    external fun translate(
        first: Long,
        second: Long,
        text: ByteArray,
    ): ByteArray

    external fun free(handle: Long)

    external fun error(): String
}

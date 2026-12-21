package dev.omalauncher.translation

import android.content.Context
import androidx.annotation.WorkerThread
import dev.omalauncher.hearing.Loaded
import dev.omalauncher.voice.ModelFiles
import java.io.File

internal class Direction(
    val from: String,
    val to: String,
    private val model: String,
    private val vocabulary: String,
    private val targetVocabulary: String?,
    private val shortlist: String,
) {
    private val id = "translate-$from-$to"

    @WorkerThread
    fun acquire(dir: File): Long =
        Loaded.acquire(
            id,
            { Native.load(File(dir, model).path, File(dir, vocabulary).path, targetVocabulary?.let { File(dir, it).path }, File(dir, shortlist).path).also { check(it != 0L) { Native.error() } } },
            Native::free,
        )

    fun release() = Loaded.release(id)
}

internal class Pack(
    val language: String,
    val toEnglish: Direction,
    val fromEnglish: Direction,
    parts: List<ModelFiles.Part>,
) {
    val files = ModelFiles("translation", "translation/$language", parts, "translation_$language")

    fun ready(context: Context) = files.downloaded(context)
}

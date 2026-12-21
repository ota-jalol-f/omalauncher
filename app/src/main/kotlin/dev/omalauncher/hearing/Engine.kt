package dev.omalauncher.hearing

import android.content.Context
import androidx.annotation.MainThread
import dev.omalauncher.audio.AudioBus
import java.util.Locale

data class Phrase(
    val text: String,
    val language: String?,
    val startedAt: Long,
    val ms: Long,
    val speaker: String? = null,
    val more: Boolean = false,
    val parts: List<Timeline.Part> = emptyList(),
)

class Ask(
    val languages: List<Locale>,
    val engine: String = Ears.AUTO,
    val pauseMs: Int = DEFAULT_PAUSE_MS,
    val speakers: SpeakerBook? = null,
    val turns: Boolean = false,
) {
    companion object {
        const val DEFAULT_PAUSE_MS = 500

        const val MIN_PAUSE_MS = 200

        const val MAX_PAUSE_MS = 3000
    }
}

@MainThread
interface Heard {
    fun partial(text: String)

    fun phrase(phrase: Phrase)

    fun ended(error: String?)
}

@MainThread
interface Listening {
    fun stop()

    fun cancel()

    fun cut(at: Long) {}
}

interface Engine {
    val id: String

    @MainThread
    fun listen(
        context: Context,
        bus: AudioBus,
        ask: Ask,
        heard: Heard,
    ): Listening
}

object Ears {
    const val AUTO = "auto"

    fun pick(
        context: Context,
        ask: Ask,
    ): Engine? {
        val asked = ask.languages.ifEmpty { listOf(Locale.getDefault()) }.map { it.language }
        val ready = LocalModel.ALL.filter { (ask.engine == AUTO || ask.engine == it.id) && it.ready(context) }
        return LocalModel.cover(ready, asked, LanguageId.ready(context))?.let(::LocalEngine)
    }

    fun warm(
        context: Context,
        ask: Ask,
    ): AutoCloseable? = (pick(context, ask) as? LocalEngine)?.warm(context, ask.speakers != null)

    fun trim() = Loaded.trim()

    fun hide() = Loaded.hide()

    internal class Need(
        val name: String,
        val files: dev.omalauncher.voice.ModelFiles,
    )

    internal fun needs(
        context: Context,
        languages: List<Locale>,
    ): List<Need>? {
        val asked = languages.ifEmpty { listOf(Locale.getDefault()) }.map { it.language }.distinct()
        val ready = LocalModel.ALL.filter { it.ready(context) }
        if (LocalModel.cover(ready, asked, LanguageId.ready(context)) != null) return emptyList()
        val chosen =
            asked.map { l ->
                ready.firstOrNull { it.knows(l) } ?: LocalModel.ALL.firstOrNull { it.languages != null && it.knows(l) } ?: LocalModel.ALL.firstOrNull { it.knows(l) } ?: return null
            }.distinct()
        val need = chosen.filter { !it.ready(context) }.map { Need(it.name, it.files) }.toMutableList()
        if (chosen.size > 1 && !LanguageId.ready(context)) need += Need(LanguageId.NAME, LanguageId.files)
        return need
    }

    fun available(context: Context) = LocalModel.ALL.any { it.ready(context) }

    fun downloaded(context: Context): Map<String, Boolean> =
        LocalModel.ALL.associate { it.id to it.ready(context) } + mapOf(LANGUAGES to LanguageId.ready(context), VOICES to Voices.ready(context))

    fun changes() = LocalModel.ALL.sumOf { it.files.changes } + LanguageId.files.changes + Voices.files.changes

    const val LANGUAGES = "languages"

    const val VOICES = "voices"
}

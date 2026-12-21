package dev.omalauncher.translation

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.WorkerThread
import java.util.Locale

object Translation {
    const val ENGLISH = "en"

    internal val packs = Firefox.packs

    val available get() = Native.loaded

    fun code(tag: String): String {
        val l = Locale.forLanguageTag(tag)
        if (l.language != "zh") return l.language
        val traditional = l.script == "Hant" || (l.script.isEmpty() && l.country in TRADITIONAL)
        return if (traditional) "zh-Hant" else "zh-Hans"
    }

    fun known(code: String) = code == ENGLISH || packs.any { it.language == code }

    fun languages(context: Context): List<String> {
        val ready = packs.filter { it.ready(context) }.map { it.language }
        return if (ready.isEmpty()) emptyList() else listOf(ENGLISH) + ready
    }

    internal fun route(
        context: Context,
        from: String,
        to: String,
    ): List<Pair<Pack, Direction>>? {
        if (from == to) return emptyList()
        fun pack(code: String) = packs.firstOrNull { it.language == code && it.ready(context) }
        val first = if (from == ENGLISH) null else (pack(from) ?: return null)
        val second = if (to == ENGLISH) null else (pack(to) ?: return null)
        return listOfNotNull(first?.let { it to it.toEnglish }, second?.let { it to it.fromEnglish })
    }

    fun changes() = packs.sumOf { it.files.changes }

    class Result(
        val text: String,
        val ms: Long,
    )

    @WorkerThread
    fun translate(
        context: Context,
        text: String,
        from: String,
        to: String,
    ): Result {
        val t = SystemClock.elapsedRealtime()
        check(available) { "this build has no offline translation" }
        val route = route(context, from, to) ?: throw MissingModel(from, to)
        if (route.isEmpty()) return Result(text, 0)
        val handles = ArrayList<Pair<Direction, Long>>()
        try {
            for ((pack, d) in route) handles += d to d.acquire(pack.files.dir(context))
            val raw = String(Native.translate(handles[0].second, handles.getOrNull(1)?.second ?: 0L, text.toByteArray()), Charsets.UTF_8)
            val out = if (to.startsWith("zh")) chinesePunctuation(raw) else raw
            val ms = SystemClock.elapsedRealtime() - t
            Log.i(TAG, "$from → $to in ${ms}ms${if (route.size > 1) " through English" else ""}, ${text.length} → ${out.length} chars")
            return Result(out, ms)
        } finally {
            handles.forEach { it.first.release() }
        }
    }

    private val halfWidth = Regex("(?<=[\\p{IsHan}])[,?!:;]")

    private val fullWidth = mapOf(',' to '，', '?' to '？', '!' to '！', ':' to '：', ';' to '；')

    fun chinesePunctuation(text: String) = halfWidth.replace(text) { fullWidth.getValue(it.value[0]).toString() }

    @WorkerThread
    fun warm(
        context: Context,
        from: String,
        to: String,
    ): List<() -> Unit> {
        val held = ArrayList<() -> Unit>()
        if (!available) return held
        for (pair in listOf(from to to, to to from)) {
            for ((pack, d) in route(context, pair.first, pair.second).orEmpty()) {
                runCatching { d.acquire(pack.files.dir(context)) }.onSuccess { held += d::release }
            }
        }
        return held
    }

    class MissingModel(
        val from: String,
        val to: String,
    ) : Exception("no offline model translates $from → $to")

    private val TRADITIONAL = setOf("TW", "HK", "MO")

    private const val TAG = "translation"
}

package dev.omalauncher.widgets.render

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch

class MarkdownLook(
    val accent: Color,
    val muted: Color,
    val codeBackground: Color,
)

object Markdown {
    private val HEADING = Regex("^(#{1,6})\\s+(.*)$")
    private val BULLET = Regex("^(\\s*)[-*+]\\s+(.*)$")
    private val NUMBERED = Regex("^(\\s*)(\\d+)[.)]\\s+(.*)$")
    private val QUOTE = Regex("^>\\s?(.*)$")
    private val RULE = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")
    private val FENCE = Regex("^\\s*```")
    private val INLINE = Regex("""(\*\*|__)(.+?)\1|~~(.+?)~~|`([^`]+)`|\[([^\]]+)]\(([^)\s]+)\)|(?<![\w*])\*(?!\s)(.+?)(?<!\s)\*(?!\w)|(?<!\w)_(?!\s)(.+?)(?<!\s)_(?!\w)""")
    private val HEADING_SIZES = listOf(1.3f, 1.18f, 1.08f)

    fun render(
        text: String,
        look: MarkdownLook,
    ): AnnotatedString =
        buildAnnotatedString {
            var inCode = false
            var first = true
            fun block(paragraph: ParagraphStyle? = null, body: () -> Unit) {
                first = false
                if (paragraph != null) {
                    val at = pushStyle(paragraph)
                    body()
                    append("\n")
                    pop(at)
                } else {
                    body()
                    append("\n")
                }
            }
            for (line in tight(text.split("\n"))) {
                if (FENCE.containsMatchIn(line)) {
                    inCode = !inCode
                    continue
                }
                if (inCode) {
                    block { withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = look.codeBackground)) { append(line) } }
                    continue
                }
                if (line.isBlank()) {
                    if (!first) append("\n")
                    continue
                }
                HEADING.matchEntire(line)?.let { m ->
                    val size = HEADING_SIZES[(m.groupValues[1].length - 1).coerceAtMost(HEADING_SIZES.size - 1)]
                    block { withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = size.em)) { inline(m.groupValues[2], look) } }
                    return@let
                } ?: RULE.matchEntire(line)?.let {
                    block { withStyle(SpanStyle(color = look.muted)) { append("―――") } }
                } ?: BULLET.matchEntire(line)?.let { m ->
                    val depth = m.groupValues[1].length / 2
                    block(ParagraphStyle(textIndent = TextIndent(firstLine = (1.2 * depth).em, restLine = (1.2 * depth + 1.2).em))) {
                        withStyle(SpanStyle(color = look.accent)) { append("•  ") }
                        inline(m.groupValues[2], look)
                    }
                } ?: NUMBERED.matchEntire(line)?.let { m ->
                    val depth = m.groupValues[1].length / 2
                    block(ParagraphStyle(textIndent = TextIndent(firstLine = (1.2 * depth).em, restLine = (1.2 * depth + 1.6).em))) {
                        withStyle(SpanStyle(color = look.accent)) { append("${m.groupValues[2]}. ") }
                        inline(m.groupValues[3], look)
                    }
                } ?: QUOTE.matchEntire(line)?.let { m ->
                    block { withStyle(SpanStyle(color = look.muted, fontStyle = FontStyle.Italic)) { append("▍ "); inline(m.groupValues[1], look) } }
                } ?: block { inline(line, look) }
            }
        }.let { if (it.text.endsWith("\n")) it.subSequence(0, it.length - 1) else it }

    private fun isItem(line: String) = BULLET.matches(line) || NUMBERED.matches(line)

    private fun tight(lines: List<String>): List<String> {
        val out = ArrayList<String>()
        var after = 0
        for ((i, line) in lines.withIndex()) {
            if (line.isNotBlank()) {
                out += line
                continue
            }
            if (out.isEmpty() || out.last().isBlank()) continue
            if (after <= i) after = (i + 1 until lines.size).firstOrNull { lines[it].isNotBlank() } ?: lines.size
            val next = lines.getOrNull(after) ?: continue
            if (isItem(out.last()) && isItem(next)) continue
            out += line
        }
        return out
    }

    private fun AnnotatedString.Builder.inline(
        text: String,
        look: MarkdownLook,
    ) {
        var at = 0
        for (m in INLINE.findAll(text)) {
            append(text.substring(at, m.range.first))
            val g = m.groupValues
            when {
                g[2].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { inline(g[2], look) }
                g[3].isNotEmpty() -> withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { inline(g[3], look) }
                g[4].isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = look.codeBackground)) { append(g[4]) }
                g[5].isNotEmpty() -> withStyle(SpanStyle(color = look.accent, textDecoration = TextDecoration.Underline)) { append(g[5]) }
                g[7].isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { inline(g[7], look) }
                g[8].isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { inline(g[8], look) }
            }
            at = m.range.last + 1
        }
        append(text.substring(at))
    }

    private inline fun AnnotatedString.Builder.withStyle(
        style: SpanStyle,
        body: AnnotatedString.Builder.() -> Unit,
    ) {
        val at = pushStyle(style)
        body()
        pop(at)
    }
}

@androidx.compose.runtime.Composable
internal fun FollowEnd(
    modifier: androidx.compose.ui.Modifier,
    content: @androidx.compose.runtime.Composable (androidx.compose.foundation.ScrollState) -> Unit,
) {
    val state = androidx.compose.foundation.rememberScrollState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var stuck by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(true) }
    val slack = with(androidx.compose.ui.platform.LocalDensity.current) { FOLLOW_SLACK_DP.dp.toPx() }
    androidx.compose.runtime.LaunchedEffect(state) {
        androidx.compose.runtime.snapshotFlow { state.maxValue }.collect { max -> if (stuck) state.scrollTo(max) }
    }
    androidx.compose.runtime.LaunchedEffect(state) {
        androidx.compose.runtime.snapshotFlow { state.value }.collect { v -> stuck = v >= state.maxValue - slack }
    }
    androidx.compose.foundation.layout.Box(modifier) {
        content(state)
        if (!stuck) {
            androidx.compose.foundation.layout.Box(
                androidx.compose.ui.Modifier
                    .align(androidx.compose.ui.Alignment.BottomCenter)
                    .padding(bottom = 8.dp)
                    .size(36.dp)
                    .background(dev.omalauncher.theme.Palette.accent, androidx.compose.foundation.shape.CircleShape)
                    .clickable {
                        stuck = true
                        scope.launch { state.animateScrollTo(state.maxValue) }
                    },
                contentAlignment = androidx.compose.ui.Alignment.Center,
            ) { dev.omalauncher.ui.Symbol(dev.omalauncher.ui.Glyph.ChevronDown, dev.omalauncher.theme.Palette.background) }
        }
    }
}

private const val FOLLOW_SLACK_DP = 24

@androidx.compose.runtime.Composable
internal fun MarkdownNode(
    text: String,
    style: androidx.compose.ui.text.TextStyle,
    modifier: androidx.compose.ui.Modifier,
) {
    val accent = dev.omalauncher.theme.Palette.accent
    val muted = dev.omalauncher.theme.Palette.muted
    val rendered = androidx.compose.runtime.remember(text, accent, muted) { Markdown.render(text, MarkdownLook(accent, muted, muted.copy(alpha = 0.22f))) }
    androidx.compose.foundation.text.BasicText(rendered, modifier, style = style)
}

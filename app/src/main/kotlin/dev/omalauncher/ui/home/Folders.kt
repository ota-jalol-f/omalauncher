package dev.omalauncher.ui.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.omalauncher.R
import dev.omalauncher.theme.Style
import dev.omalauncher.widgets.Folder
import dev.omalauncher.widgets.HomeItem
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt
import dev.omalauncher.theme.LauncherStyle
import dev.omalauncher.ui.Mono
import dev.omalauncher.theme.Palette
import dev.omalauncher.ui.TextSize
import dev.omalauncher.ui.frame
import dev.omalauncher.ui.holdsKeys
import dev.omalauncher.widgets.HomeFile
import dev.omalauncher.widgets.render.frost
import dev.omalauncher.apps.initials

@Composable
fun FolderTile(
    folder: Folder,
    preview: List<List<Pair<String, ImageBitmap?>>>,
    focused: Boolean,
    modifier: Modifier,
    onTap: () -> Unit,
    dot: Boolean = false,
) {
    val spoken = HomeFile.shownName(folder.name)?.let { stringResource(R.string.home_folder_named, it) } ?: stringResource(R.string.home_folder)
    BoxWithConstraints(
        modifier
            .tileFrame(focused)
            .clearAndSetSemantics { contentDescription = spoken }
            .pointerInput(folder.key) { detectTapGestures(onTap = { onTap() }) }
            .padding(4.dp),
    ) {
        val showLabel = showsLabel()
        val badge = tileIconSize(showLabel, full = true)
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            val plate = LauncherStyle.folderPlate
            val mini = badge * if (plate) 0.42f else 0.47f
            val gap = badge * if (plate) 0.05f else 0.06f
            Column(
                Modifier
                    .notificationDot(dot)
                    .size(if (plate) badge else mini * 2 + gap)
                    .then(if (plate) Modifier.frame(LauncherStyle.folderBorderWidth, LauncherStyle.folderPlateBorder, LauncherStyle.folderFill) else Modifier),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically),
            ) {
                for (row in preview) {
                    Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                        for ((label, icon) in row) {
                            Box(Modifier.size(mini), contentAlignment = Alignment.Center) { AppGlyph(label, icon, mini) }
                        }
                    }
                }
            }
            if (showLabel) TileLabel(HomeFile.shownName(folder.name).orEmpty())
        }
    }
}

@Composable
private fun AppGlyph(
    label: String,
    icon: ImageBitmap?,
    size: Dp,
) {
    if (icon != null) {
        Image(icon, label, Modifier.size(size), colorFilter = if (LauncherStyle.monochromeIcons) ColorFilter.tint(Palette.accent) else null)
    } else {
        BasicText(initials(label), style = Mono.copy(color = Palette.accent, fontSize = (size.value * 0.45f).sp))
    }
}

internal fun folderColumns(
    count: Int,
    columns: Int,
) = if (columns > 0) columns.coerceAtMost(count.coerceAtLeast(1)) else ceil(sqrt(count.toFloat())).toInt().coerceIn(2, 4)

internal fun autoFolderColumns(
    count: Int,
    width: Float,
    height: Float,
    tileW: Float,
    tileH: Float,
): Int {
    val first = folderColumns(count, 0)
    fun scale(cols: Int) = minOf(1f, width / (cols * tileW), height / (((count + cols - 1) / cols).coerceAtLeast(1) * tileH))
    var best = first
    for (cols in first + 1..count) {
        if (scale(cols) > scale(best)) best = cols
    }
    return best
}

internal val LocalFolderColumns = compositionLocalOf<(Folder) -> Int> { { folderColumns(it.apps.size, 0) } }

internal fun folderPreview(
    count: Int,
    cols: Int,
): List<List<Int>> {
    return (0 until 2).map { row -> (0 until minOf(2, cols)).map { row * cols + it }.filter { it < count } }.filter { it.isNotEmpty() }
}

internal fun Folder.titled(naming: Boolean) = naming || name == null || HomeFile.shownName(name) != null

internal class FolderGeometry(
    width: Int,
    height: Int,
    area: IntRect,
    cellW: Float,
    cellH: Float,
    gap: Int,
    count: Int,
    density: Density,
    columns: Int,
    val anchor: IntRect?,
    val titled: Boolean,
    bare: Boolean,
    labels: Boolean?,
) {
    private val pad = with(density) { 12.dp.roundToPx() }
    private val margin = with(density) { 16.dp.roundToPx() }
    private val head = if (titled) with(density) { 36.dp.roundToPx() } else 0
    private val gap = gap
    private val bounds = IntRect(maxOf(area.left, margin), maxOf(area.top, margin), minOf(area.right, width - margin), minOf(area.bottom, height - margin))

    val showsLabels: Boolean = labels ?: with(density) { cellH - gap > 64.dp.toPx() + 8.dp.toPx() }
    private val tileW: Float
    private val tileH: Float

    init {
        val inset = with(density) { 8.dp.toPx() }
        val labelH = with(density) { 18.dp.toPx() }
        val homeW = cellW - gap
        val homeH = cellH - gap
        val homeLabels = with(density) { homeH > 64.dp.toPx() + inset }
        val fill = if (bare) 0.95f else 0.85f
        val icon = (minOf(homeW - inset, homeH - inset - if (homeLabels) labelH else 0f) * fill).coerceAtLeast(1f)
        tileW = icon / fill + inset
        tileH = tileW + if (showsLabels) labelH else 0f
    }

    val cols =
        if (columns > 0) {
            folderColumns(count, columns)
        } else {
            autoFolderColumns(count, (bounds.width - 2 * pad).toFloat(), (bounds.height - 2 * pad - head).toFloat(), tileW + gap, tileH + gap)
        }
    private val rows = ((count + cols - 1) / cols).coerceAtLeast(1)

    private val scale =
        minOf(
            1f,
            (bounds.width - 2 * pad) / (cols * (tileW + gap)),
            (bounds.height - 2 * pad - head) / (rows * (tileH + gap)),
        ).coerceAtLeast(0.01f)
    private val w = (tileW + gap) * scale
    private val h = (tileH + gap) * scale

    val panel: IntRect =
        run {
            val pw = (cols * w).roundToInt() + 2 * pad
            val ph = (rows * h).roundToInt() + 2 * pad + head
            val left = clamp(anchor?.let { it.center.x - pw / 2 } ?: ((width - pw) / 2), bounds.left, bounds.right - pw)
            val top = clamp(anchor?.let { it.center.y - ph / 2 } ?: ((height - ph) / 2), bounds.top, bounds.bottom - ph)
            IntRect(left, top, left + pw, top + ph)
        }

    private fun clamp(
        at: Int,
        first: Int,
        last: Int,
    ) = if (last < first) (first + last) / 2 else at.coerceIn(first, last)

    val header: IntRect get() = IntRect(panel.left, panel.top, panel.right, panel.top + pad + head)

    fun app(i: Int): IntRect {
        val left = panel.left + pad + (i % cols) * w
        val top = panel.top + pad + head + (i / cols) * h
        val inner = gap * scale / 2f
        return IntRect((left + inner).roundToInt(), (top + inner).roundToInt(), (left + w - inner).roundToInt(), (top + h - inner).roundToInt())
    }
}

@Composable
internal fun FolderPanel(
    folder: Folder,
    geometry: FolderGeometry,
    render: @Composable (HomeItem, Modifier, Boolean) -> Unit,
    carried: String? = null,
    selected: String? = null,
    actions: @Composable (HomeItem) -> Unit = {},
    onBar: (IntRect?) -> Unit = {},
    naming: Boolean = false,
    onName: (String) -> Unit = {},
    onNamed: () -> Unit = {},
) {
    val density = LocalDensity.current
    val anchor = geometry.anchor
    val grow = remember(folder.key) { Animatable(if (anchor == null) 1f else 0f) }
    LaunchedEffect(folder.key) { grow.animateTo(1f, tween(160, easing = FastOutSlowInEasing)) }
    val dim = Palette.overlay
    Box(
        Modifier
            .fillMaxSize()
            .zIndex(4f)
            .pointerInput(grow) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (grow.isRunning) event.changes.forEach { it.consume() }
                    }
                }
            }
            .drawBehind { drawRect(dim.copy(alpha = LauncherStyle.folderDim * grow.value.coerceIn(0f, 1f))) }
            .holdsKeys()
            .graphicsLayer {
                if (anchor == null || size.width <= 0f || size.height <= 0f) return@graphicsLayer
                val g = grow.value
                scaleX = 0.4f + 0.6f * g
                scaleY = 0.4f + 0.6f * g
                alpha = g.coerceIn(0f, 1f)
                transformOrigin = TransformOrigin(anchor.center.x / size.width, anchor.center.y / size.height)
            },
    ) {
        val p = geometry.panel
        Box(
            Modifier
                .absoluteOffset { IntOffset(p.left, p.top) }
                .size(with(density) { p.width.toDp() }, with(density) { p.height.toDp() })
                .frost(if (LauncherStyle.folderFrost) Style.TILE_FROST_DP else 0.0) { 20f * LauncherStyle.cornerScale }
                .frame(LauncherStyle.folderBorderWidth, LauncherStyle.folderBorder ?: Color.Transparent, LauncherStyle.folderFill, radius = 20.dp),
        )
        val hd = geometry.header
        if (geometry.titled) {
            Box(
                Modifier
                    .absoluteOffset { IntOffset(hd.left, hd.top) }
                    .size(with(density) { hd.width.toDp() }, with(density) { hd.height.toDp() })
                    .padding(start = 16.dp, end = 16.dp, top = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                val style = Mono.copy(color = Palette.foreground, fontSize = TextSize.Item, textAlign = TextAlign.Center)
                if (naming) {
                    var text by remember(folder.key) { mutableStateOf(HomeFile.shownName(folder.name).orEmpty().let { TextFieldValue(it, TextRange(it.length)) }) }
                    val focus = remember { FocusRequester() }
                    var focused by remember { mutableStateOf(false) }
                    val focusManager = LocalFocusManager.current
                    LaunchedEffect(Unit) { focus.requestFocus() }
                    DisposableEffect(Unit) { onDispose(onNamed) }
                    BasicTextField(
                        value = text,
                        onValueChange = {
                            if (it.text != text.text) onName(it.text)
                            text = it
                        },
                        singleLine = true,
                        textStyle = style,
                        cursorBrush = SolidColor(Palette.accent),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .focusRequester(focus)
                                .onFocusChanged {
                                    if (focused && !it.isFocused) onNamed()
                                    focused = it.isFocused
                                },
                    )
                } else {
                    BasicText(
                        folder.name ?: stringResource(R.string.home_folder_tap_to_name),
                        style = if (folder.name == null) style.copy(color = Palette.muted) else style,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        CompositionLocalProvider(LocalTileLabels provides geometry.showsLabels, LocalBareIcons provides LauncherStyle.folderBareIcons) {
            folder.apps.forEachIndexed { i, app ->
                if (app.key == carried) return@forEachIndexed
                val r = geometry.app(i)
                key(app.key) {
                    val at = animateIntOffsetAsState(IntOffset(r.left, r.top))
                    render(
                        app,
                        Modifier
                            .absoluteOffset { at.value }
                            .size(with(density) { r.width.toDp() }, with(density) { r.height.toDp() }),
                        app.key == selected,
                    )
                }
            }
        }
        val sel = folder.apps.indexOfFirst { it.key == selected }
        if (sel >= 0) {
            val r = geometry.app(sel)
            val barGap = with(density) { 8.dp.roundToPx() }
            fun at(size: IntSize) =
                IntOffset(
                    r.left.coerceAtMost(p.right - size.width).coerceAtLeast(0),
                    (p.top - size.height - barGap).takeIf { it >= 0 } ?: (p.bottom + barGap),
                )
            DisposableEffect(Unit) { onDispose { onBar(null) } }
            Box(
                Modifier
                    .zIndex(1f)
                    .layout { measurable, constraints ->
                        val bar = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                        layout(bar.width, bar.height) { bar.place(at(IntSize(bar.width, bar.height))) }
                    }
                    .onSizeChanged { onBar(IntRect(at(it), it)) },
            ) { actions(folder.apps[sel]) }
        }
    }
}

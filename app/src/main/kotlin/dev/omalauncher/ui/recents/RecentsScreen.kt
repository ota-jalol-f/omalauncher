package dev.omalauncher.ui.recents

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.combinedClickable
import dev.omalauncher.RecentsActivity
import dev.omalauncher.recents.RecentTask
import dev.omalauncher.recents.TaskSource
import dev.omalauncher.recents.TasksAccess
import dev.omalauncher.recents.WindowMode
import dev.omalauncher.recents.groupSplits
import dev.omalauncher.recents.shizukuApp
import dev.omalauncher.recents.shownTasks
import dev.omalauncher.ui.BelowAnchorStart
import dev.omalauncher.ui.ChoicePopup
import dev.omalauncher.ui.Glyph
import dev.omalauncher.ui.Symbol
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.unit.dp
import dev.omalauncher.MainActivity
import dev.omalauncher.R
import dev.omalauncher.Runtime
import dev.omalauncher.system.openUrl
import dev.omalauncher.ui.BracketAction
import dev.omalauncher.apps.AppHit
import dev.omalauncher.apps.icons
import dev.omalauncher.apps.open
import dev.omalauncher.apps.recentApps
import dev.omalauncher.theme.LauncherStyle
import dev.omalauncher.theme.Palette
import dev.omalauncher.ui.Mono
import dev.omalauncher.ui.PanelTitle
import dev.omalauncher.ui.TextSize
import dev.omalauncher.ui.frame
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class RecentCard(
    val key: String,
    val label: String,
    icon: ImageBitmap?,
    val task: RecentTask? = null,
    val hit: AppHit? = null,
    val pair: RecentCard? = null,
) {
    var icon by mutableStateOf(icon)
    var snapshot by mutableStateOf<ImageBitmap?>(null)
}

private val shownLast = mutableListOf<RecentCard>()

private val splitPairs = mutableListOf<Pair<Int, Int>>()

private val splitApart = mutableListOf<Pair<Int, Int>>()

private const val MAX_TASKS = 24
private const val MAX_APPS = 12

@Composable
internal fun RecentsScreen(
    runtime: Runtime,
    reloads: Int,
    onClose: () -> Unit,
    onOpened: () -> Unit,
) {
    val context = LocalContext.current
    val source = runtime.tasks
    val access = source.access
    val cards = remember { mutableStateListOf<RecentCard>().apply { if (access == TasksAccess.Ready) addAll(shownLast) } }
    var loaded by remember { mutableStateOf(cards.isNotEmpty()) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(reloads, access) {
        val fresh =
            if (access == TasksAccess.Ready) {
                val hidden = setOf(RecentsActivity::class.java.name, MainActivity::class.java.name)
                val known = cards.associateBy { it.key }
                withContext(Dispatchers.IO) {
                    groupSplits(shownTasks(source.tasks(MAX_TASKS), context.packageName, hidden), splitPairs, splitApart).map { group ->
                        known[group.joinToString("+", transform = ::taskKey)] ?: groupCard(runtime, context, group)
                    }
                }
            } else {
                recentApps(runtime, MAX_APPS).map { hit -> RecentCard(hit.key, hit.label, hit.icons(runtime).first, hit = hit) }
            }
        cards.clear()
        cards += fresh
        loaded = true
        shownLast.clear()
        if (access == TasksAccess.Ready) shownLast += fresh
    }

    fun remove(card: RecentCard) {
        cards.remove(card)
        val tasks = listOfNotNull(card.task, card.pair?.task)
        if (tasks.isEmpty()) return
        scope.launch {
            withContext(Dispatchers.IO) { tasks.forEach { source.remove(it.id) } }
            if (cards.isEmpty()) onClose()
        }
    }

    val view = LocalView.current

    fun open(
        card: RecentCard,
        bounds: Rect?,
    ) {
        val task = card.task
        if (task == null) {
            card.hit?.open(runtime)
            onOpened()
            return
        }
        val bottom = card.pair?.task
        if (bottom != null) {
            splitPairs += task.id to bottom.id
            scope.launch {
                withContext(Dispatchers.IO) { source.split(task, bottom) }
                onOpened()
            }
            return
        }
        val options = bounds?.let { scaleUp(view, it) }
        scope.launch {
            val opened = withContext(Dispatchers.IO) { source.open(task.id, options) }
            if (!opened) runtime.androidApps.open(task.component, null)
            onOpened()
        }
    }

    var modes by remember { mutableStateOf(emptySet<WindowMode>()) }
    LaunchedEffect(access) { if (access == TasksAccess.Ready) modes = withContext(Dispatchers.IO) { source.windowModes() } }
    var splitFirst by remember { mutableStateOf<RecentCard?>(null) }
    BackHandler(enabled = splitFirst != null) { splitFirst = null }

    fun float(card: RecentCard) {
        val task = card.task ?: return
        val bounds = floatBounds(view)
        scope.launch {
            if (withContext(Dispatchers.IO) { source.float(task.id, bounds) }) onOpened() else open(card, null)
        }
    }

    fun split(
        first: RecentCard,
        second: RecentCard,
    ) {
        splitFirst = null
        val a = first.task ?: return
        val b = second.task ?: return
        splitPairs += a.id to b.id
        scope.launch {
            withContext(Dispatchers.IO) { source.split(a, b) }
            onOpened()
        }
    }

    fun tap(
        card: RecentCard,
        bounds: Rect?,
    ) {
        val first = splitFirst
        when {
            first == null || card.pair != null -> open(card, bounds)
            first.key == card.key -> splitFirst = null
            else -> split(first, card)
        }
    }

    val splitLabel = stringResource(R.string.recents_split)
    val floatLabel = stringResource(R.string.recents_float)
    val aloneLabel = stringResource(R.string.recents_open_alone)
    val separateLabel = stringResource(R.string.recents_separate)

    fun forget(pair: Pair<Int, Int>) {
        splitPairs.removeAll { it == pair || it == (pair.second to pair.first) }
        splitApart += pair
    }

    fun separate(card: RecentCard) {
        val top = card.task ?: return
        val bottom = card.pair ?: return
        val bottomTask = bottom.task ?: return
        forget(top.id to bottomTask.id)
        val index = cards.indexOf(card).takeIf { it >= 0 } ?: return
        val single = RecentCard(taskKey(top), card.label.substringBefore(" | "), card.icon, task = top).also { it.snapshot = card.snapshot }
        cards[index] = single
        cards.add(index + 1, bottom)
        shownLast.clear()
        shownLast += cards
    }

    fun openAlone(
        card: RecentCard,
        part: RecentCard,
    ) {
        val task = part.task ?: return
        val other = listOfNotNull(card.task, card.pair?.task).firstOrNull { it.id != task.id } ?: return
        forget(task.id to other.id)
        scope.launch {
            if (!withContext(Dispatchers.IO) { source.openAlone(task.id) }) runtime.androidApps.open(task.component, null)
            onOpened()
        }
    }

    fun menuOf(card: RecentCard): List<Pair<String, () -> Unit>> =
        if (card.pair != null && splitFirst == null) {
            val top = RecentCard(card.key, card.label.substringBefore(" | "), card.icon, task = card.task)
            listOf(
                aloneLabel.format(top.label) to { openAlone(card, top) },
                aloneLabel.format(card.pair.label) to { openAlone(card, card.pair) },
                separateLabel to { separate(card) },
            )
        } else if (card.task == null || card.pair != null || splitFirst != null) {
            emptyList()
        } else {
            listOfNotNull(
                (splitLabel to { splitFirst = card }).takeIf { WindowMode.Split in modes },
                (floatLabel to { float(card) }).takeIf { WindowMode.Float in modes },
            )
        }

    Box(
        Modifier
            .fillMaxSize()
            .background(Palette.background)
            .clickable(onClick = { if (splitFirst != null) splitFirst = null else onClose() })
            .safeDrawingPadding(),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                val picking = splitFirst
                if (picking != null) {
                    BasicText(
                        stringResource(R.string.recents_split_pick, picking.label),
                        Modifier.weight(1f),
                        style = Mono.copy(color = Palette.accent, fontSize = TextSize.Item),
                    )
                    BracketAction(stringResource(R.string.recents_cancel), Palette.muted) { splitFirst = null }
                } else {
                    Box(Modifier.weight(1f)) { PanelTitle(stringResource(R.string.recents_title)) }
                }
                if (picking == null && access == TasksAccess.Ready && cards.isNotEmpty()) {
                    BracketAction(stringResource(R.string.recents_clear_all), Palette.accent) {
                        val all = cards.toList()
                        cards.clear()
                        scope.launch {
                            withContext(Dispatchers.IO) { all.forEach { card -> card.task?.let { source.remove(it.id) } } }
                            onClose()
                        }
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (loaded && cards.isEmpty()) {
                    BasicText(stringResource(R.string.recents_empty), style = Mono.copy(color = Palette.muted, fontSize = TextSize.Item))
                } else {
                    Cards(cards, source, reloads, removable = access == TasksAccess.Ready && splitFirst == null, picked = splitFirst?.key, menuOf = ::menuOf, onOpen = ::tap, onRemove = ::remove)
                }
            }
            AccessNote(runtime, access)
        }
    }
}

/** OEM floating windows on HyperOS resize by scaling; a very wide window (1.3 tall per wide) didn't resize, 1.74 does. */
private fun floatBounds(view: View): android.graphics.Rect {
    val screenWidth = view.rootView.width
    val screenHeight = view.rootView.height
    val width = screenWidth * 65 / 100
    val tallness = (FLOAT_TALLNESS + screenHeight.toFloat() / screenWidth.coerceAtLeast(1)) / 2
    val height = (width * tallness).toInt().coerceAtMost(screenHeight * 85 / 100)
    val left = (screenWidth - width) / 2
    val top = (screenHeight - height) / 2
    return android.graphics.Rect(left, top, left + width, top + height)
}

private const val FLOAT_TALLNESS = 1.31f

private fun scaleUp(
    view: View,
    bounds: Rect,
): Bundle =
    ActivityOptions
        .makeScaleUpAnimation(view, bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt())
        .toBundle()

private fun groupCard(
    runtime: Runtime,
    context: Context,
    group: List<RecentTask>,
): RecentCard {
    val top = taskCard(runtime, context, group[0])
    val bottom = group.getOrNull(1)?.let { taskCard(runtime, context, it) } ?: return top
    return RecentCard("${top.key}+${bottom.key}", "${top.label} | ${bottom.label}", top.icon, task = top.task, pair = bottom)
}

private fun taskCard(
    runtime: Runtime,
    context: Context,
    task: RecentTask,
): RecentCard {
    val app = runtime.androidApps.apps.firstOrNull { it.component == task.component } ?: runtime.androidApps.apps.firstOrNull { it.component.packageName == task.packageName }
    val label = task.label ?: app?.label ?: packageLabel(context, task.component)
    return RecentCard(taskKey(task), label, app?.let { runtime.androidApps.icons[it.key] }, task = task)
}

private fun taskKey(task: RecentTask) = "t:${task.id}"

private fun packageIcon(
    context: Context,
    packageName: String,
): ImageBitmap? =
    runCatching {
        val size = (48 * context.resources.displayMetrics.density).toInt()
        context.packageManager.getApplicationIcon(packageName).toBitmap(size, size).asImageBitmap()
    }.getOrNull()

private fun packageLabel(
    context: Context,
    component: ComponentName,
): String =
    runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(component.packageName, 0)).toString()
    }.getOrDefault(component.packageName)

@Composable
private fun Cards(
    cards: List<RecentCard>,
    source: TaskSource,
    reloads: Int,
    removable: Boolean,
    picked: String?,
    menuOf: (RecentCard) -> List<Pair<String, () -> Unit>>,
    onOpen: (RecentCard, Rect?) -> Unit,
    onRemove: (RecentCard) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val cardWidth = minOf(maxWidth * 0.62f, 360.dp)
        val side = (maxWidth - cardWidth) / 2
        val listState = rememberLazyListState()
        LaunchedEffect(cards.firstOrNull()?.key) { listState.scrollToItem(0) }
        LazyRow(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = side),
            reverseLayout = true,
            horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            itemsIndexed(cards, key = { _, card -> card.key }) { _, card ->
                Card(card, source, reloads, cardWidth, maxHeight, removable, card.key == picked, menuOf(card), onOpen, onRemove, Modifier.animateItem())
            }
        }
    }
}

@Composable
private fun Card(
    card: RecentCard,
    source: TaskSource,
    reloads: Int,
    width: Dp,
    maxHeight: Dp,
    removable: Boolean,
    picked: Boolean,
    menu: List<Pair<String, () -> Unit>>,
    onOpen: (RecentCard, Rect?) -> Unit,
    onRemove: (RecentCard) -> Unit,
    modifier: Modifier,
) {
    val density = LocalDensity.current
    val screen = LocalConfiguration.current
    val aspect = screen.screenHeightDp.toFloat() / screen.screenWidthDp.coerceAtLeast(1)
    val context = LocalContext.current
    LaunchedEffect(card, reloads) {
        for (part in listOfNotNull(card, card.pair)) {
            val task = part.task ?: continue
            withContext(Dispatchers.IO) { source.snapshot(task.id) }?.let { part.snapshot = it.asImageBitmap() }
            if (part.icon == null) part.icon = withContext(Dispatchers.IO) { packageIcon(context, task.packageName) }
        }
    }
    val pictureHeight = minOf(width * aspect, maxHeight - 48.dp)
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var bounds by remember { mutableStateOf<Rect?>(null) }
    val dismissAt = with(density) { 160.dp.toPx() }
    val removeLabel = stringResource(R.string.recents_remove)

    fun dismiss() {
        scope.launch {
            offset.animateTo(-with(density) { (pictureHeight + 96.dp).toPx() })
            onRemove(card)
        }
    }

    Column(
        modifier
            .width(width)
            .graphicsLayer {
                translationY = offset.value
                alpha = 1f - (abs(offset.value) / (dismissAt * 2.5f)).coerceIn(0f, 0.8f)
            }.then(
                if (removable) {
                    Modifier
                        .draggable(
                            orientation = Orientation.Vertical,
                            state = rememberDraggableState { dy -> scope.launch { offset.snapTo((offset.value + dy).coerceAtMost(0f)) } },
                            onDragStopped = { velocity ->
                                if (offset.value < -dismissAt || velocity < -2000f) dismiss() else offset.animateTo(0f)
                            },
                        ).semantics { customActions = listOf(CustomAccessibilityAction(removeLabel) { dismiss(); true }) }
                        .onKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown && (event.key == Key.Delete || event.key == Key.Backspace)) {
                                dismiss()
                                true
                            } else {
                                false
                            }
                        }
                } else {
                    Modifier
                },
            ),
    ) {
        var menuOpen by remember { mutableStateOf(false) }
        Box {
            Row(
                Modifier
                    .padding(bottom = 8.dp)
                    .then(if (menu.isNotEmpty()) Modifier.clickable { menuOpen = true } else Modifier),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                card.icon?.let { Image(it, null, Modifier.size(22.dp)) }
                card.pair?.icon?.let { Image(it, null, Modifier.padding(start = 4.dp).size(22.dp)) }
                BasicText(
                    card.label,
                    Modifier.padding(start = 8.dp).weight(1f, fill = false),
                    style = Mono.copy(fontSize = TextSize.Item, color = if (picked) Palette.accent else Palette.foreground),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (menu.isNotEmpty()) Symbol(Glyph.ChevronDown, Palette.muted, Modifier.padding(start = 6.dp))
            }
            if (menuOpen) {
                ChoicePopup(menu, null, BelowAnchorStart, onDismiss = { menuOpen = false }, onPick = { it.second() }, label = { it.first })
            }
        }
        Box(
            Modifier
                .fillMaxWidth()
                .height(pictureHeight)
                .frame(if (picked) 2.dp else LauncherStyle.borderWidth, if (picked) Palette.accent else LauncherStyle.tileBorder, Palette.surface, radius = 16.dp)
                .onGloballyPositioned { bounds = it.boundsInWindow() }
                .combinedClickable(
                    onClick = { onOpen(card, bounds) },
                    onLongClick = if (menu.isNotEmpty()) ({ menuOpen = true }) else null,
                ),
            contentAlignment = Alignment.Center,
        ) {
            val bottom = card.pair
            if (bottom == null) {
                Picture(card)
            } else {
                Column(Modifier.fillMaxSize()) {
                    Picture(card, Modifier.weight(1f))
                    Spacer(Modifier.fillMaxWidth().height(3.dp).background(LauncherStyle.tileBorder))
                    Picture(bottom, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun Picture(
    card: RecentCard,
    modifier: Modifier = Modifier.fillMaxSize(),
) {
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val snapshot = card.snapshot
        val icon = card.icon
        when {
            snapshot != null -> {
                val shape = (snapshot.height.toFloat() / snapshot.width) / (maxHeight / maxWidth)
                val fits = shape in 0.8f..1.25f
                Image(
                    snapshot,
                    card.label,
                    Modifier.fillMaxSize(),
                    contentScale = if (fits) ContentScale.Crop else ContentScale.Fit,
                    alignment = if (fits) Alignment.TopCenter else Alignment.Center,
                )
            }
            icon != null -> Image(icon, card.label, Modifier.size(56.dp))
            else -> BasicText(card.label.take(1).uppercase(), style = Mono.copy(color = Palette.muted, fontSize = TextSize.Title))
        }
    }
}

@Composable
private fun AccessNote(
    runtime: Runtime,
    access: TasksAccess,
) {
    val context = LocalContext.current
    val (note, action) =
        when (access) {
            TasksAccess.Ready -> return
            TasksAccess.Unsupported -> stringResource(R.string.recents_unsupported) to null
            TasksAccess.NotInstalled ->
                stringResource(R.string.recents_no_shizuku) to
                    (stringResource(R.string.recents_get_shizuku) to { context.openUrl(SHIZUKU_URL); Unit })
            TasksAccess.NotRunning ->
                stringResource(R.string.recents_not_running) to
                    shizukuApp(context)?.let { app ->
                        stringResource(R.string.recents_open_shizuku) to {
                            runCatching { context.startActivity(Intent().setComponent(app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                            Unit
                        }
                    }
            TasksAccess.NeedsPermission -> stringResource(R.string.recents_needs_permission) to (stringResource(R.string.recents_allow) to runtime.tasks::requestPermission)
            is TasksAccess.Failed -> stringResource(R.string.recents_failed, access.reason) to null
        }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(16.dp)
            .frame(LauncherStyle.borderWidth, LauncherStyle.tileBorder, Palette.background, radius = 12.dp)
            .clickable(enabled = false) {}
            .padding(12.dp),
    ) {
        BasicText(note, style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small))
        if (action != null) {
            Spacer(Modifier.height(4.dp))
            BracketAction(action.first, Palette.accent, onClick = action.second)
        }
    }
}

private const val SHIZUKU_URL = "https://shizuku.rikka.app/download/"

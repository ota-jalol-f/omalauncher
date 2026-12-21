package dev.omalauncher.ui.assistant

import android.Manifest
import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import dev.omalauncher.widgets.render.Markdown
import dev.omalauncher.widgets.render.MarkdownLook
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.runtime.produceState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import dev.omalauncher.R
import dev.omalauncher.assistant.AgentRun
import dev.omalauncher.assistant.Assistant
import dev.omalauncher.assistant.Conversation
import dev.omalauncher.assistant.Line
import dev.omalauncher.assistant.Permission
import dev.omalauncher.assistant.PhoneModel
import dev.omalauncher.system.hasPermission
import kotlinx.coroutines.delay
import java.io.File

private object Ember {
    val bg = Color(0xFF110F0E)
    val panel = Color(0xFF1F1B19)
    val panel2 = Color(0xFF2B2522)
    val fg = Color(0xFFF6F1EC)
    val muted = Color(0xFFAB9F95)
    val faint = Color(0xFF6F655E)
    val accent = Color(0xFFFF8A5B)
    val onAccent = Color(0xFF1A0D07)
    val red = Color(0xFFC43B3B)
    val line = Color(0xFF332C28)
    val glow = listOf(Color(0xFFFF7A45), Color(0xFFFFB070), Color(0xFFE0457B))
}

private val Body = TextStyle(color = Ember.fg, fontSize = 16.sp, lineHeight = 23.sp)
private val Small = TextStyle(color = Ember.muted, fontSize = 13.sp, lineHeight = 18.sp)

@Composable
fun AssistantScreen(
    assistant: Assistant,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    var drawer by remember { mutableStateOf(false) }
    var permMenu by remember { mutableStateOf(false) }
    var attachMenu by remember { mutableStateOf(false) }
    var sessionMenu by remember { mutableStateOf<Conversation?>(null) }
    var renaming by remember { mutableStateOf<Conversation?>(null) }
    var deleting by remember { mutableStateOf<Conversation?>(null) }
    val pictures = remember { mutableStateListOf<String>() }
    val input = rememberTextFieldState()

    val scope = rememberCoroutineScope()

    fun addPicture(uri: Uri) {
        scope.launch {
            withContext(Dispatchers.IO) { assistant.picture(uri) }?.let(pictures::add)
        }
    }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris -> uris.forEach(::addPicture) }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris -> uris.forEach(::addPicture) }
    var shot by remember { mutableStateOf<File?>(null) }
    val camera =
        rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
            val f = shot
            shot = null
            if (taken && f != null) assistant.pictureFile(f)?.let(pictures::add) else f?.delete()
        }
    fun dictate() {
        assistant.startDictation { t ->
            val now = input.text.toString()
            input.setTextAndPlaceCursorAtEnd(if (now.isBlank()) t else now.trimEnd() + " " + t)
        }
    }

    var wantsVoice by remember { mutableStateOf(false) }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) if (wantsVoice) assistant.startVoice() else dictate() }

    fun withMic(voice: Boolean) {
        wantsVoice = voice
        if (!context.hasPermission(Manifest.permission.RECORD_AUDIO)) return mic.launch(Manifest.permission.RECORD_AUDIO)
        if (voice) assistant.startVoice() else dictate()
    }

    fun send() {
        assistant.stopDictation()
        val t = input.text.toString()
        if (t.isBlank() && pictures.isEmpty()) return
        assistant.send(t, pictures.toList())
        input.clearText()
        pictures.clear()
    }

    BackHandler {
        when {
            sessionMenu != null -> sessionMenu = null
            renaming != null -> renaming = null
            deleting != null -> deleting = null
            permMenu -> permMenu = false
            attachMenu -> attachMenu = false
            drawer -> drawer = false
            assistant.voice -> assistant.stopVoice()
            assistant.dictating -> assistant.stopDictation()
            else -> onExit()
        }
    }

    Box(Modifier.fillMaxSize().background(Ember.bg)) {
        if (assistant.voice) Glow(assistant, Modifier.align(Alignment.BottomCenter))
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            TopBar(assistant, onMenu = { drawer = true }, onPermission = { permMenu = true })
            Messages(assistant, Modifier.weight(1f).fillMaxWidth())
            assistant.problem?.let { p ->
                BasicText(p, Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), style = Small.copy(color = Ember.accent))
            }
            AgentStrip(assistant)
            if (assistant.voice) {
                VoiceBar(
                    assistant,
                    onStop = {
                        val t = assistant.stopVoice()
                        if (t.isNotBlank()) input.setTextAndPlaceCursorAtEnd(t)
                    },
                )
            } else {
                Composer(
                    assistant,
                    input,
                    pictures,
                    onAttach = { attachMenu = true },
                    onMic = { if (assistant.dictating) assistant.stopDictation() else withMic(voice = false) },
                    onVoice = { withMic(voice = true) },
                    onSend = ::send,
                )
            }
        }
        if (attachMenu) {
            Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { attachMenu = false }) {
                Column(
                    Modifier
                        .safeDrawingPadding()
                        .imePadding()
                        .align(Alignment.BottomStart)
                        .padding(start = 14.dp, bottom = 74.dp)
                        .widthIn(min = 190.dp, max = 260.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Ember.panel2)
                        .border(1.dp, Ember.line, RoundedCornerShape(16.dp))
                        .padding(vertical = 6.dp),
                ) {
                    AttachRow(Lines.Camera, stringResource(R.string.assistant_camera)) {
                        attachMenu = false
                        val f = assistant.newPictureFile()
                        shot = f
                        runCatching { camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", f)) }.onFailure { shot = null }
                    }
                    AttachRow(Lines.Photo, stringResource(R.string.assistant_gallery)) {
                        attachMenu = false
                        runCatching { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                    }
                    AttachRow(Lines.File, stringResource(R.string.assistant_file)) {
                        attachMenu = false
                        runCatching { files.launch("*/*") }
                    }
                }
            }
        }
        if (permMenu) PermissionMenu(assistant, onDismiss = { permMenu = false })
        AnimatedVisibility(drawer, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).clickable(remember { MutableInteractionSource() }, null) { drawer = false })
        }
        AnimatedVisibility(drawer, enter = slideInHorizontally { -it }, exit = slideOutHorizontally { -it }) {
            Drawer(
                assistant,
                onOpen = {
                    assistant.open(it)
                    drawer = false
                },
                onNew = {
                    assistant.newConversation()
                    drawer = false
                },
                onMenu = { sessionMenu = it },
            )
        }
        sessionMenu?.let { c ->
            Sheet(onDismiss = { sessionMenu = null }) {
                BasicText(c.title, Modifier.padding(horizontal = 20.dp, vertical = 10.dp), style = Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                MenuRow(Lines.Pin, stringResource(if (c.pinned) R.string.assistant_unpin else R.string.assistant_pin)) {
                    assistant.pin(c.id)
                    sessionMenu = null
                }
                MenuRow(Lines.Edit, stringResource(R.string.assistant_rename)) {
                    renaming = c
                    sessionMenu = null
                }
                MenuRow(Lines.Restart, stringResource(R.string.assistant_restart)) {
                    assistant.restart(c.id)
                    sessionMenu = null
                    drawer = false
                }
                MenuRow(Lines.Trash, stringResource(R.string.assistant_delete), color = Ember.red) {
                    deleting = c
                    sessionMenu = null
                }
            }
        }
        renaming?.let { c -> RenameDialog(c, onDone = { t -> if (t.isNotBlank()) assistant.rename(c.id, t.trim()); renaming = null }) }
        deleting?.let { c ->
            Dialog(onDismiss = { deleting = null }) {
                BasicText(stringResource(R.string.assistant_delete_confirm, c.title), style = Body)
                Spacer(Modifier.height(18.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(stringResource(R.string.assistant_cancel), Ember.muted) { deleting = null }
                    TextButton(stringResource(R.string.assistant_delete), Ember.red) {
                        assistant.delete(c.id)
                        deleting = null
                    }
                }
            }
        }
    }
}

@Composable
private fun TopBar(
    assistant: Assistant,
    onMenu: () -> Unit,
    onPermission: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(Lines.Menu, Ember.fg, onClick = onMenu)
        Column(Modifier.weight(1f).padding(horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            BasicText(
                assistant.conversation?.title ?: stringResource(R.string.assistant_new),
                style = Body.copy(fontWeight = FontWeight.Medium, fontSize = 15.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            assistant.agent?.let { BasicText(it.name, style = Small.copy(fontSize = 12.sp), maxLines = 1) }
        }
        PermissionChip(assistant.permission, onPermission)
    }
}

@Composable
private fun PermissionChip(
    p: Permission,
    onClick: () -> Unit,
) {
    val bypass = p == Permission.Bypass
    Row(
        Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (bypass) Ember.red else Ember.panel)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(permIcon(p), if (bypass) Color.White else Ember.fg, 15.dp)
        Spacer(Modifier.width(5.dp))
        BasicText(stringResource(permName(p)), style = Small.copy(color = if (bypass) Color.White else Ember.fg, fontSize = 13.sp, lineHeight = 15.sp))
    }
}

private fun permIcon(p: Permission) =
    when (p) {
        Permission.Ask -> Lines.Shield
        Permission.Auto -> Lines.Spark
        Permission.Bypass -> Lines.Bolt
    }

private fun permName(p: Permission) =
    when (p) {
        Permission.Ask -> R.string.assistant_perm_ask
        Permission.Auto -> R.string.assistant_perm_auto
        Permission.Bypass -> R.string.assistant_perm_bypass
    }

private fun permHint(p: Permission) =
    when (p) {
        Permission.Ask -> R.string.assistant_perm_ask_hint
        Permission.Auto -> R.string.assistant_perm_auto_hint
        Permission.Bypass -> R.string.assistant_perm_bypass_hint
    }

@Composable
private fun PermissionMenu(
    assistant: Assistant,
    onDismiss: () -> Unit,
) {
    Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss)) {
        Column(
            Modifier
                .safeDrawingPadding()
                .align(Alignment.TopEnd)
                .padding(top = 52.dp, end = 10.dp)
                .widthIn(max = 280.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Ember.panel)
                .border(1.dp, Ember.line, RoundedCornerShape(14.dp))
                .padding(vertical = 6.dp),
        ) {
            PermissionChoices(assistant) { onDismiss() }
        }
    }
}

@Composable
private fun PermissionChoices(
    assistant: Assistant,
    picked: () -> Unit,
) {
    for (p in Permission.entries) {
        Row(
            Modifier.fillMaxWidth().clickable {
                assistant.choosePermission(p)
                picked()
            }.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(permIcon(p), if (p == Permission.Bypass) Ember.red else Ember.fg, 18.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                BasicText(stringResource(permName(p)), style = Body.copy(fontSize = 15.sp, color = if (p == Permission.Bypass) Ember.red else Ember.fg))
                BasicText(stringResource(permHint(p)), style = Small.copy(fontSize = 12.sp))
            }
            if (assistant.permission == p) Glyph(Lines.Check, Ember.fg, 18.dp)
        }
    }
}

@Composable
private fun Messages(
    assistant: Assistant,
    modifier: Modifier,
) {
    val list = rememberLazyListState()
    val count = assistant.lines.size
    val last = assistant.lines.lastOrNull()?.text?.length ?: 0
    LaunchedEffect(count, last, assistant.thinking) {
        if (count > 0) list.animateScrollToItem(count + if (assistant.thinking) 1 else 0)
    }
    if (count == 0 && !assistant.thinking) {
        Box(modifier, contentAlignment = Alignment.Center) {
            BasicText(stringResource(R.string.assistant_empty), Modifier.padding(32.dp), style = Small.copy(fontSize = 15.sp))
        }
        return
    }
    SelectionContainer(modifier) {
        LazyColumn(Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Spacer(Modifier.height(4.dp)) }
            itemsIndexed(assistant.lines) { _, l -> Message(assistant, l) }
            if (assistant.thinking && assistant.lines.lastOrNull()?.who.let { it == "me" || it == "picture" || it == "note" }) item { Thinking() }
            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun Message(
    assistant: Assistant,
    l: Line,
) {
    when {
        l.who == "me" ->
            Box(Modifier.fillMaxWidth().padding(start = 56.dp, end = 14.dp), contentAlignment = Alignment.CenterEnd) {
                BasicText(
                    l.text,
                    Modifier.clip(RoundedCornerShape(18.dp)).background(Ember.panel2).padding(horizontal = 14.dp, vertical = 9.dp),
                    style = Body,
                )
            }
        l.who == "picture" ->
            Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp), contentAlignment = Alignment.CenterEnd) {
                Picture(assistant, l.text, 160.dp)
            }
        l.who == "note" ->
            BasicText(l.text, Modifier.fillMaxWidth().padding(horizontal = 24.dp), style = Small.copy(fontSize = 12.sp, color = Ember.faint))
        l.who == "phone" ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                BasicText(stringResource(R.string.assistant_talker_phone), style = Small.copy(fontSize = 12.sp, color = Ember.faint))
                Spacer(Modifier.height(3.dp))
                Rendered(l.text, Modifier)
            }
        else -> Rendered(l.text, Modifier.fillMaxWidth().padding(horizontal = 18.dp))
    }
}

@Composable
private fun Rendered(
    text: String,
    modifier: Modifier,
) {
    val shown = remember(text) { Markdown.render(text, MarkdownLook(Ember.accent, Ember.muted, Ember.panel2)) }
    BasicText(shown, modifier, style = Body)
}

@Composable
private fun Picture(
    assistant: Assistant,
    guest: String,
    size: Dp,
) {
    val bitmap by produceState<ImageBitmap?>(null, guest) { value = withContext(Dispatchers.IO) { assistant.thumbnail(guest) } }
    val b = bitmap
    if (b != null) {
        Image(b, null, Modifier.size(size).clip(RoundedCornerShape(12.dp)), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
    } else {
        Box(Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(Ember.panel2), contentAlignment = Alignment.Center) {
            Glyph(Lines.File, Ember.muted, 24.dp)
        }
    }
}

@Composable
private fun Thinking() {
    val t = rememberInfiniteTransition()
    val a by t.animateFloat(0.3f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse))
    Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(Ember.fg.copy(alpha = a)))
        if (PhoneModel.loading) {
            Spacer(Modifier.width(10.dp))
            BasicText(stringResource(R.string.assistant_loading_model), style = Small)
        }
    }
}

@Composable
private fun AgentStrip(assistant: Assistant) {
    val r = assistant.run ?: return
    val ask = r.asks.firstOrNull()
    if (ask == null && r.queue.isEmpty() && !(r.busy && r.steps.isNotEmpty())) return
    var open by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = System.currentTimeMillis()
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Ember.panel)
            .border(1.dp, Ember.line, RoundedCornerShape(14.dp)),
    ) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Pulse(ask != null)
            Spacer(Modifier.width(8.dp))
            BasicText(
                r.now + if (r.queue.isNotEmpty()) " · " + stringResource(R.string.assistant_queued, r.queue.size) else "",
                Modifier.weight(1f),
                style = Small.copy(color = Ember.fg),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            BasicText(elapsed(r, now), style = Small.copy(fontSize = 12.sp))
            IconButton(Lines.Stop, Ember.fg, 18.dp, onClick = assistant::stopAgent)
        }
        if (ask != null) {
            Column(Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
                BasicText(ask.what, style = Small.copy(color = Ember.fg))
                Spacer(Modifier.height(8.dp))
                if (ask.choices.isNotEmpty()) {
                    for (c in ask.choices) {
                        Pill(c, Ember.panel2, Ember.fg) { r.answer(ask.id, true, c) }
                        Spacer(Modifier.height(6.dp))
                    }
                } else if (ask.question == null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill(stringResource(R.string.assistant_yes), Ember.accent, Ember.onAccent) { r.answer(ask.id, true) }
                        Pill(stringResource(R.string.assistant_no), Ember.panel2, Ember.fg) { r.answer(ask.id, false) }
                    }
                }
            }
        } else if (open) {
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
                for (s in r.steps.takeLast(8)) BasicText("· $s", style = Small.copy(fontSize = 12.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                for (q in r.queue) BasicText("… $q", style = Small.copy(fontSize = 12.sp, color = Ember.faint), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private fun elapsed(
    r: AgentRun,
    now: Long,
): String {
    if (!r.busy || r.since == 0L) return ""
    val s = ((now - r.since) / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

@Composable
private fun Pulse(warm: Boolean) {
    val t = rememberInfiniteTransition()
    val a by t.animateFloat(0.35f, 1f, infiniteRepeatable(tween(900), RepeatMode.Reverse))
    Box(Modifier.size(8.dp).clip(CircleShape).background((if (warm) Ember.glow[1] else Ember.accent).copy(alpha = a)))
}

@Composable
private fun Composer(
    assistant: Assistant,
    input: TextFieldState,
    pictures: MutableList<String>,
    onAttach: () -> Unit,
    onMic: () -> Unit,
    onVoice: () -> Unit,
    onSend: () -> Unit,
) {
    val dictating = assistant.dictating
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp)) {
        if (pictures.isNotEmpty()) {
            Row(Modifier.padding(bottom = 6.dp, start = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (p in pictures.toList()) {
                    Box(
                        Modifier.clip(RoundedCornerShape(10.dp)).background(Ember.panel2).clickable { pictures.remove(p) }.padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Glyph(Lines.Photo, Ember.muted, 14.dp)
                            Spacer(Modifier.width(4.dp))
                            BasicText(p.substringAfterLast('/').takeLast(14), style = Small.copy(fontSize = 12.sp))
                            Spacer(Modifier.width(4.dp))
                            Glyph(Lines.Close, Ember.muted, 12.dp)
                        }
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(Ember.panel).padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            if (dictating) {
                IconButton(Lines.Close, Ember.fg, onClick = assistant::cancelDictation)
            } else {
                IconButton(Lines.Plus, Ember.fg, onClick = onAttach)
            }
            Box(Modifier.weight(1f).heightIn(max = 160.dp).padding(horizontal = 4.dp, vertical = 10.dp)) {
                if (dictating) {
                    val typed = input.text.toString().trimEnd()
                    val now = listOf(assistant.said, assistant.heard).filter { it.isNotBlank() }.joinToString(" ")
                    val shown =
                        buildAnnotatedString {
                            append(typed)
                            if (now.isNotEmpty()) {
                                if (typed.isNotEmpty()) append(" ")
                                withStyle(SpanStyle(color = Ember.muted)) { append(now) }
                            }
                        }
                    if (shown.isEmpty()) {
                        BasicText(stringResource(R.string.assistant_listening), style = Body.copy(color = Ember.faint))
                    } else {
                        BasicText(shown, Modifier.verticalScroll(rememberScrollState(), reverseScrolling = true), style = Body)
                    }
                } else {
                    if (input.text.isEmpty()) BasicText(stringResource(R.string.assistant_message_hint), style = Body.copy(color = Ember.faint))
                    BasicTextField(
                        input,
                        Modifier.fillMaxWidth(),
                        textStyle = Body,
                        cursorBrush = SolidColor(Ember.accent),
                        lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
                    )
                }
            }
            val empty = input.text.isBlank() && pictures.isEmpty() && !dictating
            if (dictating) {
                LiveMic(assistant.level, onClick = onMic)
            } else {
                IconButton(Lines.Mic, if (empty) Ember.fg else Ember.muted, onClick = onMic)
            }
            Spacer(Modifier.width(2.dp))
            if (empty) {
                RoundButton(Lines.Wave, Ember.bg, Ember.fg, onClick = onVoice)
            } else {
                RoundButton(Lines.Send, Ember.bg, Ember.fg, onClick = onSend)
            }
        }
    }
}

@Composable
private fun LiveMic(
    level: Float,
    onClick: () -> Unit,
) {
    val l by animateFloatAsState(level, tween(90))
    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(44.dp)) {
            val r = size.minDimension / 2
            drawCircle(Ember.accent.copy(alpha = 0.25f + 0.25f * l), radius = r * (0.82f + 0.18f * l))
        }
        Box(Modifier.size(36.dp).clip(CircleShape).background(Ember.accent).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
            Glyph(Lines.Mic, Ember.onAccent, 20.dp)
        }
    }
}

@Composable
private fun VoiceBar(
    assistant: Assistant,
    onStop: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
        val heard = assistant.heard
        val status =
            when {
                heard.isNotEmpty() -> heard
                assistant.speaking -> ""
                assistant.thinking -> ""
                else -> stringResource(R.string.assistant_listening)
            }
        BasicText(
            status,
            Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(horizontal = 8.dp, vertical = 6.dp),
            style = Body.copy(color = if (heard.isNotEmpty()) Ember.fg else Ember.muted, fontSize = 17.sp),
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Lines.Close, Ember.fg, Ember.panel, onClick = assistant::cancelHeard)
            Spacer(Modifier.weight(1f))
            RoundButton(Lines.Stop, Ember.fg, Ember.panel, onClick = onStop)
            Spacer(Modifier.width(12.dp))
            RoundButton(Lines.Send, Ember.bg, Ember.fg, onClick = assistant::sendHeard)
        }
    }
}

@Composable
private fun Glow(
    assistant: Assistant,
    modifier: Modifier,
) {
    val t = rememberInfiniteTransition()
    val phase by t.animateFloat(0f, 1f, infiniteRepeatable(tween(if (assistant.speaking) 1400 else 3600, easing = LinearEasing)))
    val breath by t.animateFloat(0.85f, 1.1f, infiniteRepeatable(tween(1800), RepeatMode.Reverse))
    val talking = assistant.heard.isNotEmpty()
    val strength by animateFloatAsState(
        when {
            assistant.speaking -> 1f
            talking -> 0.7f + 0.3f * assistant.level
            assistant.thinking -> 0.6f
            else -> 0.45f + 0.4f * assistant.level
        },
        tween(150),
    )
    Canvas(modifier.fillMaxWidth().fillMaxHeight(0.42f)) {
        val w = size.width
        val h = size.height
        for ((i, c) in Ember.glow.withIndex()) {
            val x = w * (0.2f + 0.3f * i + 0.18f * kotlin.math.sin((phase + i / 3f) * 2 * Math.PI).toFloat())
            val r = h * (0.7f + 0.25f * i) * breath * (0.6f + 0.4f * strength)
            drawCircle(
                Brush.radialGradient(listOf(c.copy(alpha = 0.55f * strength), Color.Transparent), center = Offset(x, h * 1.05f), radius = r),
                radius = r,
                center = Offset(x, h * 1.05f),
            )
        }
    }
}

@Composable
private fun Drawer(
    assistant: Assistant,
    onOpen: (String) -> Unit,
    onNew: () -> Unit,
    onMenu: (Conversation) -> Unit,
) {
    val search = rememberTextFieldState()
    var section by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier
            .fillMaxHeight()
            .fillMaxWidth(0.86f)
            .widthIn(max = 420.dp)
            .background(Ember.bg)
            .border(0.5.dp, Ember.line)
            .safeDrawingPadding()
            .imePadding(),
    ) {
        Row(Modifier.fillMaxWidth().clickable(onClick = onNew).padding(horizontal = 18.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(Lines.NewChat, Ember.fg, 20.dp)
            Spacer(Modifier.width(12.dp))
            BasicText(stringResource(R.string.assistant_new_chat), style = Body.copy(fontWeight = FontWeight.Medium))
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp).clip(RoundedCornerShape(12.dp)).background(Ember.panel).padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(Lines.Search, Ember.muted, 18.dp)
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f)) {
                if (search.text.isEmpty()) BasicText(stringResource(R.string.assistant_search), style = Body.copy(color = Ember.faint, fontSize = 15.sp))
                BasicTextField(search, Modifier.fillMaxWidth(), textStyle = Body.copy(fontSize = 15.sp), cursorBrush = SolidColor(Ember.accent), lineLimits = TextFieldLineLimits.SingleLine)
            }
        }
        val q = search.text.toString().trim()
        val all = assistant.conversations.all.filter { q.isEmpty() || it.title.contains(q, true) || it.first.contains(q, true) }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 8.dp)) {
            val pinned = all.filter { it.pinned }
            if (pinned.isNotEmpty()) {
                Label(stringResource(R.string.assistant_pinned))
                for (c in pinned) SessionRow(assistant, c, onOpen, onMenu)
            }
            val rest = all.filter { !it.pinned }
            if (rest.isNotEmpty()) {
                Label(stringResource(R.string.assistant_conversations))
                for (c in rest) SessionRow(assistant, c, onOpen, onMenu)
            }
        }
        var settings by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().border(0.5.dp, Ember.line)) {
            Row(Modifier.fillMaxWidth().clickable { settings = !settings }.padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(Lines.Gear, Ember.muted, 18.dp)
                Spacer(Modifier.width(12.dp))
                BasicText(stringResource(R.string.assistant_settings), Modifier.weight(1f), style = Body.copy(fontSize = 15.sp))
                Glyph(if (settings) Lines.Down else Lines.Up, Ember.muted, 16.dp)
            }
            AnimatedVisibility(settings) {
                Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
                    val agent = assistant.agent
                    SettingRow(Lines.Agent, stringResource(R.string.assistant_agent), agent?.name ?: stringResource(R.string.assistant_no_agents), section == "agent") {
                        section = if (section == "agent") null else "agent"
                    }
                    if (section == "agent") {
                        for (a in assistant.voiceAgents) Choice(a.name, a.bin == agent?.bin) { assistant.chooseAgent(a.bin) }
                    }
                    SettingRow(permIcon(assistant.permission), stringResource(R.string.assistant_permissions), stringResource(permName(assistant.permission)), section == "perm") {
                        section = if (section == "perm") null else "perm"
                    }
                    if (section == "perm") PermissionChoices(assistant) {}
                    Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Glyph(Lines.Wave, Ember.muted, 18.dp)
                        Spacer(Modifier.width(12.dp))
                        BasicText(stringResource(R.string.assistant_speed), Modifier.weight(1f), style = Body.copy(fontSize = 15.sp))
                        BasicText("%.1f×".format(assistant.rate), style = Small)
                    }
                    Slider(assistant.rate, Assistant.MIN_RATE, Assistant.MAX_RATE, 0.1f, Modifier.padding(start = 48.dp, end = 18.dp, top = 4.dp, bottom = 6.dp), assistant::chooseRate)
                }
            }
        }
    }
}

@Composable
private fun Slider(
    value: Float,
    min: Float,
    max: Float,
    step: Float,
    modifier: Modifier,
    onChange: (Float) -> Unit,
) {
    var width by remember { mutableStateOf(1) }
    fun at(x: Float): Float {
        val f = (x / width).coerceIn(0f, 1f)
        val v = min + f * (max - min)
        return (Math.round(v / step) * step).coerceIn(min, max)
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(32.dp)
            .onSizeChanged { width = it.width.coerceAtLeast(1) }
            .pointerInput(min, max) {
                detectTapGestures { onChange(at(it.x)) }
            }.pointerInput(min, max) {
                detectHorizontalDragGestures { change, _ -> onChange(at(change.position.x)) }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val f = ((value - min) / (max - min)).coerceIn(0f, 1f)
        Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(Ember.panel2))
        Box(Modifier.fillMaxWidth(f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Ember.accent))
        Canvas(Modifier.fillMaxWidth().height(32.dp)) {
            drawCircle(Ember.fg, radius = 9.dp.toPx(), center = Offset(f * size.width, size.height / 2))
        }
    }
}

@Composable
private fun Label(text: String) = BasicText(text, Modifier.padding(start = 18.dp, top = 12.dp, bottom = 4.dp), style = Small.copy(fontSize = 12.sp, color = Ember.faint))

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SessionRow(
    assistant: Assistant,
    c: Conversation,
    onOpen: (String) -> Unit,
    onMenu: (Conversation) -> Unit,
) {
    val selected = c.id == assistant.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Ember.panel else Color.Transparent)
            .combinedClickable(onClick = { onOpen(c.id) }, onLongClick = { onMenu(c) })
            .padding(start = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (c.pinned) {
                    Glyph(Lines.Pin, Ember.muted, 13.dp)
                    Spacer(Modifier.width(4.dp))
                }
                BasicText(c.title, style = Body.copy(fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            val agent = assistant.voiceAgents.firstOrNull { it.bin == c.agent }?.name ?: c.agent
            BasicText(
                agent + " · " + DateUtils.getRelativeTimeSpanString(c.updated, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS),
                style = Small.copy(fontSize = 12.sp),
                maxLines = 1,
            )
        }
        IconButton(Lines.Dots, Ember.muted, 20.dp) { onMenu(c) }
    }
}

@Composable
private fun SettingRow(
    icon: ImageVector,
    title: String,
    value: String,
    open: Boolean,
    onClick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, Ember.muted, 18.dp)
        Spacer(Modifier.width(12.dp))
        BasicText(title, Modifier.weight(1f), style = Body.copy(fontSize = 15.sp))
        BasicText(value, Modifier.widthIn(max = 150.dp), style = Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.width(6.dp))
        Glyph(if (open) Lines.Up else Lines.Down, Ember.muted, 16.dp)
    }
}

@Composable
private fun Choice(
    text: String,
    picked: Boolean,
    onClick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 48.dp, end = 18.dp, top = 9.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicText(text, Modifier.weight(1f), style = Body.copy(fontSize = 15.sp, color = if (picked) Ember.fg else Ember.muted))
        if (picked) Glyph(Lines.Check, Ember.fg, 18.dp)
    }
}

@Composable
private fun Sheet(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss)) {
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .background(Ember.panel)
                .clickable(remember { MutableInteractionSource() }, null) {}
                .safeDrawingPadding()
                .padding(vertical = 10.dp),
            content = content,
        )
    }
}

@Composable
private fun Dialog(
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss).imePadding(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .padding(28.dp)
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Ember.panel)
                .clickable(remember { MutableInteractionSource() }, null) {}
                .padding(20.dp),
            content = content,
        )
    }
}

@Composable
private fun RenameDialog(
    c: Conversation,
    onDone: (String) -> Unit,
) {
    val state = rememberTextFieldState(c.title)
    Dialog(onDismiss = { onDone("") }) {
        BasicText(stringResource(R.string.assistant_rename), style = Body.copy(fontWeight = FontWeight.Medium))
        Spacer(Modifier.height(12.dp))
        BasicTextField(
            state,
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Ember.panel2).padding(12.dp),
            textStyle = Body,
            cursorBrush = SolidColor(Ember.accent),
            lineLimits = TextFieldLineLimits.SingleLine,
        )
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(stringResource(R.string.assistant_cancel), Ember.muted) { onDone("") }
            TextButton(stringResource(R.string.assistant_save), Ember.accent) { onDone(state.text.toString()) }
        }
    }
}

@Composable
private fun MenuRow(
    icon: ImageVector,
    text: String,
    color: Color = Ember.fg,
    onClick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, color, 20.dp)
        Spacer(Modifier.width(14.dp))
        BasicText(text, style = Body.copy(color = color))
    }
}

@Composable
private fun AttachRow(
    icon: ImageVector,
    text: String,
    onClick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, Ember.fg, 20.dp)
        Spacer(Modifier.width(12.dp))
        BasicText(text, style = Body.copy(fontSize = 15.sp))
    }
}

@Composable
private fun TextButton(
    text: String,
    color: Color,
    onClick: () -> Unit,
) = BasicText(text, Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 10.dp), style = Body.copy(color = color, fontWeight = FontWeight.Medium))

@Composable
private fun Pill(
    text: String,
    bg: Color,
    fg: Color,
    onClick: () -> Unit,
) = BasicText(text, Modifier.clip(RoundedCornerShape(14.dp)).background(bg).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 6.dp), style = Small.copy(color = fg))

@Composable
private fun Glyph(
    icon: ImageVector,
    color: Color,
    size: Dp,
) = Image(icon, null, Modifier.size(size), colorFilter = ColorFilter.tint(color))

@Composable
private fun IconButton(
    icon: ImageVector,
    color: Color,
    size: Dp = 22.dp,
    onClick: () -> Unit,
) {
    Box(Modifier.size(size + 20.dp).clip(CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) { Glyph(icon, color, size) }
}

@Composable
private fun RoundButton(
    icon: ImageVector,
    fg: Color,
    bg: Color,
    onClick: () -> Unit,
) {
    Box(Modifier.size(44.dp).clip(CircleShape).background(bg).clickable(onClick = onClick), contentAlignment = Alignment.Center) { Glyph(icon, fg, 22.dp) }
}

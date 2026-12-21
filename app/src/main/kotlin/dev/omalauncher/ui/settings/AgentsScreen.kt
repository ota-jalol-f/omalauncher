package dev.omalauncher.ui.settings

import androidx.compose.ui.platform.LocalContext
import dev.omalauncher.assistant.PhoneModel
import dev.omalauncher.theme.Style
import dev.omalauncher.ui.LocalPanelScrollEnd
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.omalauncher.R
import dev.omalauncher.Runtime
import dev.omalauncher.linux.AGENTS
import dev.omalauncher.linux.Agent
import dev.omalauncher.linux.JobState
import dev.omalauncher.widgets.AgentPrompt
import dev.omalauncher.widgets.AgentPrompts
import dev.omalauncher.widgets.PromptStatus
import dev.omalauncher.widgets.compareAgentPromptCommand
import dev.omalauncher.widgets.editAgentPromptCommand
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.omalauncher.ui.ActionsRow
import dev.omalauncher.ui.BracketAction
import dev.omalauncher.ui.Glyph
import dev.omalauncher.ui.JobLog
import dev.omalauncher.ui.Symbol
import dev.omalauncher.ui.Mono
import dev.omalauncher.ui.OverlayPanel
import dev.omalauncher.theme.Palette
import dev.omalauncher.ui.ReadingWidth
import dev.omalauncher.ui.TextSize
import dev.omalauncher.ui.card
import dev.omalauncher.ui.passesKeys
import dev.omalauncher.ui.takesPassedKeys

@Composable
fun AgentsScreen(
    runtime: Runtime,
    onDismiss: () -> Unit,
    onOpen: (Agent) -> Unit,
    onAgent: (title: String, command: (bin: String) -> String) -> Unit,
) {
    val store = runtime.agents
    val scope = rememberCoroutineScope()
    var voiceOpen by rememberSaveable { mutableStateOf(false) }
    var agentsOpen by rememberSaveable { mutableStateOf(false) }
    var promptsOpen by rememberSaveable { mutableStateOf(false) }
    var phoneOpen by rememberSaveable { mutableStateOf(false) }
    var widgetsOpen by rememberSaveable { mutableStateOf(false) }
    val list = rememberLazyListState()
    val promptAgent: (String, (String) -> String) -> Unit = { title, command ->
        if (store.default != null) {
            onAgent(title, command)
        } else {
            agentsOpen = true
            scope.launch { list.animateScrollToItem(0) }
        }
    }
    OverlayPanel(stringResource(R.string.ai_title), onDismiss, contentWidth = ReadingWidth, scrollsUnderBars = true) {
        LazyColumn(state = list, contentPadding = LocalPanelScrollEnd.current, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "voice-head") { SectionHead(stringResource(R.string.ai_voice_app), voiceOpen) { voiceOpen = !voiceOpen } }
            if (voiceOpen) {
                item(key = "voice-assistant") { VoiceAppRow(stringResource(R.string.assistant_title), stringResource(R.string.ai_voice_app_assistant), runtime.assistant.replacesVoice) { runtime.assistant.chooseReplacesVoice(true) } }
                item(key = "voice-author") { VoiceAppRow(stringResource(R.string.activity_voice), stringResource(R.string.ai_voice_app_voice), !runtime.assistant.replacesVoice) { runtime.assistant.chooseReplacesVoice(false) } }
            }
            item(key = "agents-head") { SectionHead(stringResource(R.string.ai_agents), agentsOpen) { agentsOpen = !agentsOpen } }
            if (agentsOpen) {
                item(key = "agents-intro") { Intro(stringResource(R.string.agents_intro)) }
                items(AGENTS, key = { it.bin }) { agent ->
                    AgentRow(
                        agent = agent,
                        installed = agent in store.installed,
                        state = store.states[agent.bin] ?: JobState.Idle,
                        onInstall = { scope.launch { store.install(agent) } },
                        onRemove = { scope.launch { store.remove(agent) } },
                        onOpen = { onOpen(agent) },
                    )
                }
            }
            item(key = "phone-model-head") { SectionHead(stringResource(R.string.ai_phone_model), phoneOpen) { phoneOpen = !phoneOpen } }
            if (phoneOpen) {
                item(key = "phone-model") {
                    if (PhoneModel.fits(LocalContext.current)) {
                        ModelRow(PhoneModel.NAME, PhoneModel.files, null, R.string.ai_phone_model_about)
                    } else {
                        Intro(stringResource(R.string.ai_phone_model_memory))
                    }
                }
            }
            item(key = "prompts-head") { SectionHead(stringResource(R.string.prompts_title), promptsOpen) { promptsOpen = !promptsOpen } }
            if (promptsOpen) item(key = "prompts") { Prompts(runtime, promptAgent) }
            item(key = "widgets-head") { SectionHead(stringResource(R.string.ai_widgets), widgetsOpen) { widgetsOpen = !widgetsOpen } }
            if (widgetsOpen) {
                item(key = "widgets-intro") { Intro(stringResource(R.string.ai_widgets_intro)) }
                item(key = "widgets-model") {
                    ChoiceRow(
                        R.string.ai_model,
                        listOf("default" to R.string.ai_default, "opus" to R.string.ai_model_opus, "sonnet" to R.string.ai_model_sonnet, "haiku" to R.string.ai_model_haiku),
                        Style.AGENT_MODEL,
                        runtime.style,
                    )
                }
                item(key = "widgets-effort") {
                    ChoiceRow(
                        R.string.ai_effort,
                        listOf("default" to R.string.ai_default, "low" to R.string.ai_effort_low, "medium" to R.string.ai_effort_medium, "high" to R.string.ai_effort_high),
                        Style.AGENT_EFFORT,
                        runtime.style,
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHead(
    title: String,
    open: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(title, Modifier.weight(1f), style = Mono.copy(color = Palette.accent, fontSize = TextSize.Item))
        Symbol(if (open) Glyph.ChevronUp else Glyph.ChevronDown, Palette.muted)
    }
}

@Composable
private fun Intro(text: String) = BasicText(text, style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small))

@Composable
private fun VoiceAppRow(
    name: String,
    about: String,
    picked: Boolean,
    onPick: () -> Unit,
) {
    Column(Modifier.card(10.dp)) {
        ActionsRow(
            actions = {
                if (picked) {
                    BasicText(stringResource(R.string.ai_voice_app_picked), style = Mono.copy(color = Palette.green))
                } else {
                    BracketAction(stringResource(R.string.ai_voice_app_pick), Palette.accent, Modifier.takesPassedKeys().passesKeys(), onPick)
                }
            },
        ) {
            Column {
                BasicText(name, style = Mono.copy(fontSize = TextSize.Item))
                BasicText(about, style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small))
            }
        }
    }
}

@Composable
private fun AgentRow(
    agent: Agent,
    installed: Boolean,
    state: JobState,
    onInstall: () -> Unit,
    onRemove: () -> Unit,
    onOpen: () -> Unit,
) {
    Column(
        Modifier.card(10.dp),
    ) {
        ActionsRow(
            actions = {
                when {
                    state is JobState.Working -> BasicText("${stringResource(state.action)}…", style = Mono.copy(color = Palette.accent))
                    installed -> {
                        BracketAction(stringResource(R.string.agents_open), Palette.green, Modifier.takesPassedKeys(), onOpen)
                        BracketAction(stringResource(R.string.agents_remove), Palette.red, Modifier.passesKeys(), onRemove)
                    }
                    else -> BracketAction(stringResource(R.string.agents_install), Palette.accent, Modifier.takesPassedKeys().passesKeys(), onInstall)
                }
            },
        ) {
            Column {
                BasicText(agent.name, style = Mono.copy(fontSize = TextSize.Item))
                BasicText(stringResource(agent.description), style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small))
            }
        }
        JobLog(state)
    }
}

@Composable
private fun Prompts(
    runtime: Runtime,
    onAgent: (title: String, command: (bin: String) -> String) -> Unit,
) {
    val dir = runtime.widgets.promptsDir
    val scope = rememberCoroutineScope()
    var statuses by remember { mutableStateOf(emptyMap<AgentPrompt, PromptStatus>()) }

    suspend fun load() {
        statuses = withContext(Dispatchers.IO) { AgentPrompt.entries.associateWith { AgentPrompts.status(dir, it, runtime.provisioner::recorded) } }
    }
    LifecycleResumeEffect(Unit) {
        val job = scope.launch { load() }
        onPauseOrDispose { job.cancel() }
    }

    fun reset(prompts: List<AgentPrompt>) {
        scope.launch {
            withContext(Dispatchers.IO) { prompts.forEach { runCatching { AgentPrompts.reset(dir, it, runtime.provisioner::replace) } } }
            load()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Intro(stringResource(R.string.prompts_intro, "~/${AgentPrompts.GUEST_DIR}"))
        for (prompt in AgentPrompt.entries) {
            val status = statuses[prompt] ?: PromptStatus.Stock
            PromptRow(
                prompt,
                status,
                onEdit = { onAgent("Edit prompt ${prompt.fileName}") { editAgentPromptCommand(it, prompt) } },
                onCompare = { onAgent("Compare prompt ${prompt.fileName}") { compareAgentPromptCommand(it, prompt) } },
                onReset = { reset(listOf(prompt)) },
            )
        }
        if (statuses.values.any { it != PromptStatus.Stock }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                BracketAction(stringResource(R.string.prompts_reset_all), Palette.red) { reset(AgentPrompt.entries) }
            }
        }
    }
}

@Composable
private fun PromptRow(
    prompt: AgentPrompt,
    status: PromptStatus,
    onEdit: () -> Unit,
    onCompare: () -> Unit,
    onReset: () -> Unit,
) {
    ActionsRow(
        Modifier.card(10.dp),
        actions = {
            BracketAction(stringResource(R.string.prompts_edit), Palette.accent, onClick = onEdit)
            if (status == PromptStatus.AuthorNewer) BracketAction(stringResource(R.string.prompts_compare), Palette.green, onClick = onCompare)
            if (status != PromptStatus.Stock) BracketAction(stringResource(R.string.prompts_reset), Palette.red, onClick = onReset)
        },
    ) {
        Column {
            BasicText(stringResource(prompt.label), style = Mono.copy(fontSize = TextSize.Item))
            BasicText(
                stringResource(
                    when (status) {
                        PromptStatus.Stock -> R.string.prompts_as_authors
                        PromptStatus.Edited -> R.string.prompts_edited
                        PromptStatus.AuthorNewer -> R.string.prompts_author_newer
                    },
                ),
                style = Mono.copy(color = if (status == PromptStatus.AuthorNewer) Palette.accent else Palette.muted, fontSize = TextSize.Small),
            )
        }
    }
}

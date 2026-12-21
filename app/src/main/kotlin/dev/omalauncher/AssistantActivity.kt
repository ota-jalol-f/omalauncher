package dev.omalauncher

import android.content.Context
import android.content.Intent
import android.os.Bundle
import dev.omalauncher.ui.assistant.AssistantScreen
import dev.omalauncher.SettingsPage
import dev.omalauncher.widgets.editByVoicePrompt

class AssistantActivity : InstantActivity() {
    override fun create(savedInstanceState: Bundle?) {
        if (!runtime.bootstrap.wanted) {
            finishAndRemoveTask()
            return
        }
        if (runtime.linuxStopped) {
            runtime.openSettings(SettingsPage.Linux)
            finishAndRemoveTask()
            return
        }
        runtime.start()
        val again = savedInstanceState != null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        runtime.assistant.opened(if (again) null else about(intent))
        setInstantContent {
            AssistantScreen(runtime.assistant, onExit = ::backInstantly)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        runtime.assistant.opened(about(intent))
    }

    private fun about(intent: Intent): Pair<String, String>? {
        val name = intent.getStringExtra(EXTRA_EDIT) ?: return null
        val spec = runtime.widgets.specs.firstOrNull { it.file.name == name } ?: return null
        return getString(R.string.voice_note_edit, spec.name) to editByVoicePrompt(spec)
    }

    override fun onStart() {
        super.onStart()
        runtime.assistant.warm()
    }

    override fun onStop() {
        if (!isChangingConfigurations) {
            runtime.assistant.stopDictation()
            runtime.assistant.stopVoice()
            runtime.assistant.hidden()
        }
        super.onStop()
    }

    companion object {
        private const val EXTRA_EDIT = "edit"

        fun edit(
            context: Context,
            name: String,
        ): Intent = Intent(context, AssistantActivity::class.java).putExtra(EXTRA_EDIT, name)
    }
}

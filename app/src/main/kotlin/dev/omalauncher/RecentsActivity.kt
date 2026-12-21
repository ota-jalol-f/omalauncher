package dev.omalauncher

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import dev.omalauncher.ui.recents.RecentsScreen

class RecentsActivity : InstantActivity() {
    private var reloads by mutableIntStateOf(0)

    override fun create(savedInstanceState: Bundle?) {
        if (intent.action == Intent.ACTION_CREATE_SHORTCUT) {
            setResult(RESULT_OK, shortcutResult())
            finish()
            return
        }
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
        runtime.start()
        setInstantContent {
            BackHandler(onBack = ::closeInstantly)
            RecentsScreen(runtime, reloads, onClose = ::closeInstantly, onOpened = ::finishAndRemoveTask)
        }
    }

    override fun onResume() {
        super.onResume()
        runtime.tasks.refreshAccess()
        reloads++
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        reloads++
    }

    /** Android 8 deprecated these extras for launchers only; gesture and shortcut apps still read them. */
    @Suppress("DEPRECATION")
    private fun shortcutResult(): Intent =
        Intent()
            .putExtra(Intent.EXTRA_SHORTCUT_INTENT, intent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            .putExtra(Intent.EXTRA_SHORTCUT_NAME, getString(R.string.recents_tile))
            .putExtra(Intent.EXTRA_SHORTCUT_ICON_RESOURCE, Intent.ShortcutIconResource.fromContext(this, R.mipmap.ic_launcher))

    companion object {
        const val ACTION = "dev.omalauncher.action.RECENTS"

        fun intent(context: Context): Intent = Intent(context, RecentsActivity::class.java).setAction(ACTION)
    }
}

package dev.omalauncher.ui.settings

import android.Manifest
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.omalauncher.R
import dev.omalauncher.Runtime
import dev.omalauncher.desk.shell.ShellStarter
import dev.omalauncher.theme.Palette
import dev.omalauncher.ui.BracketAction
import dev.omalauncher.ui.Mono
import dev.omalauncher.ui.OverlayPanel
import dev.omalauncher.ui.ReadingWidth
import dev.omalauncher.ui.TextSize
import dev.omalauncher.ui.card
import dev.omalauncher.ui.rememberAskPermission

@Composable
internal fun deskServiceStatus(runtime: Runtime): String {
    val host = runtime.desk
    host.serviceChanges.collectAsState().value
    return stringResource(
        when {
            host.shell.up && host.starter.paired -> R.string.desk_service_ready
            host.shell.up -> R.string.desk_service_unpaired
            else -> R.string.desk_service_off
        },
    )
}

@Composable
fun DeskServiceScreen(
    runtime: Runtime,
    onDismiss: () -> Unit,
) {
    val host = runtime.desk
    host.serviceChanges.collectAsState().value
    val starter = host.starter
    val up = host.shell.up
    val askNotifications = rememberAskPermission(Manifest.permission.POST_NOTIFICATIONS)
    OverlayPanel(stringResource(R.string.desk_service_title), onDismiss, contentWidth = ReadingWidth) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BasicText(stringResource(R.string.desk_service_about), Modifier.padding(vertical = 8.dp), style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small))
            Column(Modifier.card(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                BasicText(stringResource(R.string.desk_settings_shell), style = Mono.copy(fontSize = TextSize.Item))
                val state =
                    when {
                        up -> R.string.desk_shell_running
                        starter.state == ShellStarter.State.STARTING -> R.string.desk_shell_starting
                        starter.state == ShellStarter.State.PAIRING -> R.string.desk_shell_pairing
                        else -> R.string.desk_shell_stopped
                    }
                BasicText(stringResource(state), style = Mono.copy(color = Palette.foreground, fontSize = TextSize.Small))
                if (up && !starter.paired) BasicText(stringResource(R.string.desk_shell_unpaired), style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small))
                starter.problem?.takeIf { !up }?.let { BasicText(it, style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small)) }
                if (!starter.paired) BasicText(stringResource(R.string.desk_shell_pair_steps), style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    when {
                        !starter.paired ->
                            BracketAction(stringResource(R.string.desk_shell_pair_now), Palette.foreground) {
                                askNotifications()
                                host.pairShell()
                            }
                        !up -> BracketAction(stringResource(R.string.desk_shell_start), Palette.foreground) { host.startShell(byUser = true) }
                    }
                }
            }
        }
    }
}

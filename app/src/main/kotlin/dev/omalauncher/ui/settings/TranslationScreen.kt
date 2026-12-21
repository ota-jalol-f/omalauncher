package dev.omalauncher.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.omalauncher.R
import dev.omalauncher.translation.Translation
import dev.omalauncher.ui.Mono
import dev.omalauncher.ui.OverlayPanel
import dev.omalauncher.theme.Palette
import dev.omalauncher.ui.ReadingWidth
import dev.omalauncher.ui.TextSize
import java.text.Collator
import java.util.Locale

@Composable
fun TranslationScreen(onDismiss: () -> Unit) {
    val shown = LocalConfiguration.current.locales[0]
    OverlayPanel(stringResource(R.string.translation_title), onDismiss, contentWidth = ReadingWidth) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val about = if (Translation.available) R.string.translation_about else R.string.translation_unavailable
            BasicText(stringResource(about), Modifier.padding(vertical = 8.dp), style = Mono.copy(color = Palette.muted, fontSize = TextSize.Small))
            if (Translation.available) {
                val packs = remember(shown) { Translation.packs.sortedWith(compareBy(Collator.getInstance(shown)) { name(it.language, shown) }) }
                for (pack in packs) ModelRow(name(pack.language, shown), pack.files, null, R.string.translation_pack)
            }
        }
    }
}

private fun name(
    code: String,
    shown: Locale,
): String {
    val l = Locale.forLanguageTag(code)
    val language = l.getDisplayLanguage(shown)
    return if (l.script.isEmpty()) language else "$language (${l.getDisplayScript(shown)})"
}

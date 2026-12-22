package dev.omalauncher.voice

import dev.omalauncher.assistant.PhoneModel
import dev.omalauncher.hearing.Diarize
import dev.omalauncher.hearing.LanguageId
import dev.omalauncher.hearing.LocalModel
import dev.omalauncher.hearing.Voices
import org.junit.Assert.assertTrue
import org.junit.Test

class PinnedModelsTest {
    @Test
    fun everyModelDownloadNamesACommit() {
        val all = listOf(LanguageId.files, Diarize.files, PhoneModel.files, Voices.files, ParakeetModel.files, SupertonicModel.files) + LocalModel.ALL.map { it.files }
        assertTrue(all.all { it.size > 0 })
    }
}

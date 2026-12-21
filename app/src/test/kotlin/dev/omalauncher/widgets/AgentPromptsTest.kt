package dev.omalauncher.widgets

import dev.omalauncher.upgrade.ManagedFiles
import dev.omalauncher.widgets.lang.OwlKind
import dev.omalauncher.widgets.lang.sha256Hex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

class AgentPromptsTest {
    @get:Rule val tmp = TemporaryFolder()

    private val locale = Locale.getDefault()

    @After fun clear() {
        AgentPrompts.dir = null
        Locale.setDefault(locale)
    }

    private val dir get() = File(tmp.root, "prompts")

    private fun spec(kind: OwlKind) = WidgetSpec(File("/data/widgets/my-${kind.word}.owl"), "my ${kind.word}", 0, 0, null, kind = kind)

    private fun commands() =
        OwlKind.entries.flatMap { kind ->
            val spec = spec(kind)
            listOf(
                newOwlCommand("claude", kind),
                newOwlCommand("codex", kind, 3),
                editWidgetCommand("claude", spec),
                editWidgetCommand("claude", spec, "it broke {name}."),
                fixDependenciesCommand("claude", spec, "error: {x}"),
                editByVoicePrompt(spec),
                publishWidgetCommand("claude", spec),
                checkSecretsCommand("gemini", spec),
            )
        }

    private fun provision() = ManagedFiles(tmp.root, File(tmp.root, "managed.json")).sync(AgentPrompts.managed(dir))

    @Test fun fillsKnownVariablesAndKeepsOtherBraces() {
        val filled = AgentPrompts.fill("{name} in {file}: requires { pacman: [] }, {unknown}, {} and {name}", mapOf("name" to "clock", "file" to "{file}.owl"))
        assertEquals("clock in {file}.owl: requires { pacman: [] }, {unknown}, {} and clock", filled)
    }

    @Test fun stockFilesHoldTheirVariables() {
        for (prompt in AgentPrompt.entries) {
            val stock = prompt.stock()
            for (variable in prompt.variables) assertTrue("${prompt.fileName} lacks {$variable}", stock.contains("{$variable}"))
            assertTrue(prompt.variables.all { it in AgentPrompts.VARIABLES })
        }
        assertEquals(AgentPrompt.entries.size, AgentPrompt.entries.map { it.fileName }.toSet().size)
    }

    @Test fun theStockFilesGiveTheSameCommandsAsTheCode() {
        for (language in listOf("en", "ru")) {
            Locale.setDefault(Locale.forLanguageTag(language))
            val code = commands()
            provision()
            AgentPrompts.dir = dir
            assertEquals(code, commands())
            AgentPrompts.dir = null
        }
    }

    @Test fun userFileWinsOverStockOverCode() {
        AgentPrompts.dir = dir
        assertEquals(AgentPrompt.Edit.stock(), AgentPrompts.template(AgentPrompt.Edit))
        AgentPrompts.stock(dir, AgentPrompt.Edit).apply { parentFile.mkdirs() }.writeText("stock {name}\n")
        assertEquals("stock {name}", AgentPrompts.template(AgentPrompt.Edit))
        AgentPrompts.user(dir, AgentPrompt.Edit).writeText("mine: {name} {\"owl\": {name}}\n")
        assertTrue(editWidgetCommand("claude", spec(OwlKind.Widget)).contains("mine: my widget {\"owl\": my widget}"))
        AgentPrompts.user(dir, AgentPrompt.Edit).writeText("\n")
        assertEquals("stock {name}", AgentPrompts.template(AgentPrompt.Edit))
    }

    @Test fun voiceKeepsWhatToChangeLast() {
        AgentPrompts.dir = dir
        AgentPrompts.user(dir, AgentPrompt.EditByVoice).apply { parentFile.mkdirs() }.writeText("fix {dir}/{file}")
        assertEquals("fix /root/.config/omalauncher/widgets/my-app.owl What I want changed:", editByVoicePrompt(spec(OwlKind.App)).replace(Regex(" Talk with me in \\w+\\."), ""))
    }

    @Test fun status() {
        val stock = "v2".toByteArray()
        assertEquals(PromptStatus.Stock, AgentPrompts.status("v2".toByteArray(), stock, sha256Hex("v1".toByteArray())))
        assertEquals(PromptStatus.Stock, AgentPrompts.status(null, stock, null))
        assertEquals(PromptStatus.Edited, AgentPrompts.status("mine".toByteArray(), stock, sha256Hex(stock)))
        assertEquals(PromptStatus.Edited, AgentPrompts.status("mine".toByteArray(), stock, null))
        assertEquals(PromptStatus.AuthorNewer, AgentPrompts.status("mine".toByteArray(), stock, sha256Hex("v1".toByteArray())))
    }

    @Test fun resetKeepsABackupAndFollowsTheAuthorAgain() {
        val files = ManagedFiles(tmp.root, File(tmp.root, "managed.json"))
        files.sync(AgentPrompts.managed(dir))
        val user = AgentPrompts.user(dir, AgentPrompt.Fix)
        user.writeText("mine")
        AgentPrompts.stock(dir, AgentPrompt.Fix).writeText("newer")
        assertEquals(PromptStatus.AuthorNewer, AgentPrompts.status(dir, AgentPrompt.Fix, files::recorded))
        AgentPrompts.reset(dir, AgentPrompt.Fix, files::replace)
        assertEquals("mine", File(dir, "fix.md.bak").readText())
        assertEquals("newer", user.readText())
        assertEquals(PromptStatus.Stock, AgentPrompts.status(dir, AgentPrompt.Fix, files::recorded))
        files.sync(AgentPrompts.managed(dir))
        assertEquals(AgentPrompt.Fix.stock() + "\n", user.readText())
    }

    @Test fun readmeNamesEveryFile() {
        val readme = AgentPrompts.readme()
        for (prompt in AgentPrompt.entries) assertTrue(readme.contains(prompt.fileName))
        assertFalse(readme.contains("review"))
        assertTrue(WidgetEngine.agentGuide(BuildLimits(readsTexts = true, readsCallLog = true, usesScreen = true)).contains("\n\n## The launcher's prompts\n\n"))
    }
}

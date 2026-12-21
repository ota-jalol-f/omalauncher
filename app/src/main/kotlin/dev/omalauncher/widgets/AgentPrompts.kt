package dev.omalauncher.widgets

import androidx.annotation.StringRes
import dev.omalauncher.R
import dev.omalauncher.linux.Proot
import dev.omalauncher.upgrade.Managed
import dev.omalauncher.upgrade.Policy
import dev.omalauncher.upgrade.writeAtomically
import dev.omalauncher.widgets.lang.OwlKind
import dev.omalauncher.widgets.lang.sha256Hex
import java.io.File

enum class AgentPrompt(
    val fileName: String,
    @StringRes val label: Int,
    val button: String,
    val variables: List<String>,
    val stock: () -> String,
) {
    NewWidget(
        "new-widget.md",
        R.string.prompts_new_widget,
        "\"create with an agent › widget\" in the home menu, and the empty page for widgets",
        listOf("page_note"),
        { newOwlPrompt(OwlKind.Widget, "{page_note}") },
    ),
    NewFace("new-face.md", R.string.prompts_new_face, "the empty page left of the home pages", listOf("page_note"), { newOwlPrompt(OwlKind.Face, "{page_note}") }),
    NewApp("new-app.md", R.string.prompts_new_app, "\"create with an agent › app\" in the home menu", listOf("page_note"), { newOwlPrompt(OwlKind.App, "{page_note}") }),
    NewPanel("new-panel.md", R.string.prompts_new_panel, "\"create with an agent › panel\" in the home menu", listOf("page_note"), { newOwlPrompt(OwlKind.Panel, "{page_note}") }),
    NewKeybar("new-keybar.md", R.string.prompts_new_keybar, "a new terminal key bar (no button uses it yet)", listOf("page_note"), { newOwlPrompt(OwlKind.Keybar, "{page_note}") }),
    NewStrip("new-strip.md", R.string.prompts_new_strip, "a new app strip (no button uses it yet)", listOf("page_note"), { newOwlPrompt(OwlKind.Strip, "{page_note}") }),
    NewWallpaper("new-wallpaper.md", R.string.store_kind_wallpaper, "settings › style › wallpaper, a new animated one", listOf("page_note"), { newOwlPrompt(OwlKind.Wallpaper, "{page_note}") }),
    Edit(
        "edit.md",
        R.string.prompts_edit_owl,
        "\"edit\" on a widget, face, app or panel, and on the key bar and the strip in settings › style",
        listOf("what", "name", "file"),
        { editPrompt("{what}", "{name}", "{file}", null) },
    ),
    Fix(
        "fix.md",
        R.string.prompts_fix,
        "\"fix\" on a widget whose packages failed to install",
        listOf("what", "name", "file", "problem"),
        { editPrompt("{what}", "{name}", "{file}", "{problem}") },
    ),
    EditByVoice(
        "edit-by-voice.md",
        R.string.prompts_edit_by_voice,
        "\"edit by voice\": the agent gets this, then \"What I want changed:\" and what you said",
        listOf("what", "name", "dir", "file"),
        { editByVoiceText("{what}", "{name}", "{dir}", "{file}") },
    ),
    Publish(
        "publish.md",
        R.string.prompts_publish,
        "\"publish\" when sharing a widget of yours",
        listOf("what", "file", "place", "kind", "name"),
        { publishPrompt("{what}", "{file}", "{place}", "{kind}", "{name}") },
    ),
    CheckSecrets(
        "check-secrets.md",
        R.string.prompts_check_secrets,
        "\"check for secrets with agent\" when sharing a widget",
        listOf("what", "name", "file"),
        { checkSecretsPrompt("{what}", "{name}", "{file}") },
    ),
    ;

    fun text(vararg values: Pair<String, String>) = AgentPrompts.fill(AgentPrompts.template(this), values.toMap())

    companion object {
        fun newOwl(kind: OwlKind) =
            when (kind) {
                OwlKind.Widget -> NewWidget
                OwlKind.Face -> NewFace
                OwlKind.App -> NewApp
                OwlKind.Panel -> NewPanel
                OwlKind.Keybar -> NewKeybar
                OwlKind.Strip -> NewStrip
                OwlKind.Wallpaper -> NewWallpaper
            }
    }
}

enum class PromptStatus { Stock, Edited, AuthorNewer }

object AgentPrompts {
    const val GUEST_DIR = ".config/omalauncher/prompts"
    private const val STOCK_DIR = ".stock"
    private val VARIABLE = Regex("""\{(\w+)\}""")

    val VARIABLES =
        mapOf(
            "name" to "the widget's name",
            "file" to "its file name, like clock.owl",
            "what" to "what it is: home-screen widget, face, app, panel, terminal key bar or app strip",
            "problem" to "what went wrong, with pacman's last lines",
            "page_note" to "a sentence giving the page number when it's for the empty page left of home, else nothing",
            "place" to "where its file goes in the store's repository, which differs by kind",
            "kind" to "its kind in one word, for the pull request's title: widget, face, app, panel, keybar or strip",
            "dir" to "the widgets folder, ${Proot.GUEST_HOME}/${WidgetEngine.GUEST_DIR}; the file is {dir}/{file}",
        )

    @Volatile
    var dir: File? = null

    fun fill(
        template: String,
        values: Map<String, String>,
    ) = VARIABLE.replace(template) { values[it.groupValues[1]] ?: it.value }

    fun template(prompt: AgentPrompt): String = dir?.let { d -> listOf(user(d, prompt), stock(d, prompt)).firstNotNullOfOrNull(::read) } ?: prompt.stock()

    fun user(
        dir: File,
        prompt: AgentPrompt,
    ) = File(dir, prompt.fileName)

    fun stock(
        dir: File,
        prompt: AgentPrompt,
    ) = File(dir, "$STOCK_DIR/${prompt.fileName}")

    private fun read(file: File) = runCatching { file.readText() }.getOrNull()?.trimEnd()?.takeIf { it.isNotEmpty() }

    private fun content(prompt: AgentPrompt) = prompt.stock() + "\n"

    fun managed(dir: File): List<Managed> =
        AgentPrompt.entries.flatMap { prompt ->
            listOf(
                Managed.text(stock(dir, prompt), Policy.Owned) { content(prompt) },
                Managed.text(user(dir, prompt), Policy.Seeded) { content(prompt) },
            )
        } + Managed.text(File(dir, "README.md"), Policy.Owned) { readme() }

    fun status(
        user: ByteArray?,
        stock: ByteArray?,
        recorded: String?,
    ) = when {
        user == null || stock == null || user.contentEquals(stock) -> PromptStatus.Stock
        recorded != null && recorded != sha256Hex(stock) -> PromptStatus.AuthorNewer
        else -> PromptStatus.Edited
    }

    fun status(
        dir: File,
        prompt: AgentPrompt,
        recorded: (File) -> String?,
    ): PromptStatus {
        val user = user(dir, prompt)
        return status(bytes(user), bytes(stock(dir, prompt)), recorded(user))
    }

    fun reset(
        dir: File,
        prompt: AgentPrompt,
        replace: (File, ByteArray) -> Unit,
    ) {
        val stockBytes = bytes(stock(dir, prompt)) ?: return
        val userBytes = bytes(user(dir, prompt))
        if (userBytes != null && !userBytes.contentEquals(stockBytes)) writeAtomically(File(dir, "${prompt.fileName}.bak"), userBytes)
        replace(user(dir, prompt), stockBytes)
    }

    private fun bytes(file: File) = if (file.isFile) runCatching { file.readBytes() }.getOrNull() else null

    val GUIDE =
        "\n" +
            """
            ## The launcher's prompts

            What the launcher tells you when the user taps one of its agent buttons (a new widget, edit, fix, publish…) is
            in ~/$GUEST_DIR, a file per button, which the user may edit; $STOCK_DIR/ there holds the author's versions, and
            README.md there explains them.
            """.trimIndent() + "\n"

    fun readme() =
        buildString {
            append(
                """
                # Prompts

                What the launcher tells a coding agent when you tap one of its agent buttons. Each file here is one
                prompt: edit it to change what the agent is told. The launcher fills in the variables in braces below;
                any other braces stay as written. It then adds a sentence asking the agent to talk in the launcher's
                language, so a prompt doesn't need one.

                | file | button | variables |
                |---|---|---|
                """.trimIndent(),
            )
            append("\n")
            for (prompt in AgentPrompt.entries) {
                append("| ${prompt.fileName} | ${prompt.button} | ${prompt.variables.joinToString(" ") { "`{$it}`" }} |\n")
            }
            append("\n## Variables\n\n")
            for ((name, meaning) in VARIABLES) append("- `{$name}`: $meaning\n")
            append(
                """

                ## The author's versions

                $STOCK_DIR/ holds the prompts as the launcher's author wrote them. The launcher overwrites them on every
                update, so don't edit them. A prompt here that you haven't edited follows the author's new versions; once
                you edit it, updates leave it alone. If you delete one, the launcher uses its $STOCK_DIR/ version.

                To see how yours differs from the author's: `diff $STOCK_DIR/edit.md edit.md`. To go back to the author's:
                `cp $STOCK_DIR/edit.md edit.md`. Settings › coding agents › prompts shows which ones you edited, and which
                of those the author has changed since; its reset keeps your old version as edit.md.bak.
                """.trimIndent(),
            )
            append("\n")
        }
}

package dev.omalauncher.linux

class LinuxDefaults(
    proot: Proot,
) {
    class App(
        val entry: String,
        val name: String,
    )

    private val shell by lazy { GuestShell(proot) }

    suspend fun browsers(): List<App> = apps("grep -qs '^MimeType=.*x-scheme-handler/https' \"\$f\"")

    suspend fun browser(): String = output("xdg-settings get default-web-browser").trim().ifEmpty { ANDROID }

    suspend fun chooseBrowser(entry: String) = output("xdg-settings set default-web-browser ${shellQuote(entry)}")

    suspend fun type(guestPath: String): String = output("gio info -a standard::content-type -- ${shellQuote(guestPath)} | sed -n 's/^ *standard::content-type: //p'").trim()

    suspend fun handler(type: String): App? =
        output("xdg-mime query default ${shellQuote(type)}").trim().takeIf { it.isNotEmpty() && it != ANDROID }?.let { entry -> openers(type).firstOrNull { it.entry == entry } }

    suspend fun openers(type: String): List<App> {
        val pattern = "^MimeType=(.*;)?" + type.replace(Regex("[^A-Za-z0-9/_-]")) { "\\" + it.value } + ";"
        return apps("grep -qsE ${shellQuote(pattern)} \"\$f\" && ! grep -qs '^Terminal=true' \"\$f\"")
    }

    suspend fun choose(
        type: String,
        entry: String,
    ) = output("xdg-mime default ${shellQuote(entry)} ${shellQuote(type)}")

    suspend fun open(
        entry: String,
        guestPath: String,
    ) = output(
        "for dir in \"\${XDG_DATA_HOME:-\$HOME/.local/share}/applications\" /usr/local/share/applications /usr/share/applications; do " +
            "[ -f \"\$dir\"/${shellQuote(entry)} ] && { setsid -f gio launch \"\$dir\"/${shellQuote(entry)} ${shellQuote(guestPath)} >/dev/null 2>&1; break; }; done",
    )

    private suspend fun apps(test: String): List<App> =
        output(
            "for dir in \"\${XDG_DATA_HOME:-\$HOME/.local/share}/applications\" /usr/local/share/applications /usr/share/applications; do " +
                "for f in \"\$dir\"/*.desktop; do $test && ! grep -qs '^NoDisplay=true' \"\$f\" && " +
                "printf '%s\\t%s\\n' \"\${f##*/}\" \"\$(grep -m1 '^Name=' \"\$f\" | cut -d= -f2-)\"; done; done",
        ).lines().mapNotNull { line -> line.split('\t').takeIf { it.size == 2 && it[0].isNotBlank() }?.let { App(it[0], it[1].ifBlank { it[0].removeSuffix(".desktop") }) } }
            .distinctBy { it.entry }

    private suspend fun output(script: String) = runCatching { shell.run(script, timeoutSeconds = 20).out }.getOrDefault("")

    companion object {
        const val ANDROID = "omalauncher-browser.desktop"
    }
}

package dev.omalauncher.linux

import android.system.Os
import android.util.Log
import dev.omalauncher.LogText
import dev.omalauncher.upgrade.Managed
import dev.omalauncher.upgrade.Policy
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.concurrent.thread

private const val TAG = "open"

/**
 * `xdg-open` for the guest: URLs are written to a FIFO in the shared runtime
 * dir and opened with Android's browser. That's what makes agent logins work:
 * the OAuth page opens on the phone and redirects back to the agent's
 * localhost listener, since the guest shares the phone's network.
 */
class OpenBridge(
    private val proot: Proot,
    private val onOpenLink: (url: String, openedBy: List<Int>) -> Unit,
    private val onOpenFiles: (String) -> Unit,
    private val onOpenFile: (String, File) -> Unit,
    private val onOpenVoice: () -> Unit,
    private val onOpenTerminal: () -> Unit,
    private val onEdit: (String, String) -> Unit,
) {
    private val fifo = File(proot.runtimeDir, "open.fifo")
    private val guestFifo = "${Proot.GUEST_RUNTIME_DIR}/${fifo.name}"

    private var started = false

    fun start() {
        if (started) return
        started = true
        fifo.delete()
        thread(name = "open-bridge", isDaemon = true) {
            while (true) {
                // Each writer closes the FIFO after one URL; reopen for the next.
                try {
                    if (!fifo.exists()) Os.mkfifo(fifo.path, "600".toInt(8))
                    fifo.bufferedReader().useLines { lines -> lines.forEach(::open) }
                } catch (e: Exception) {
                    Log.w(TAG, "bridge failed; retrying", e)
                    Thread.sleep(1000)
                }
            }
        }
    }

    private fun open(target: String) {
        val url = target.trim()
        if (url.startsWith(LINK_PREFIX)) {
            val (pids, link) = openedBy(url.removePrefix(LINK_PREFIX))
            return onOpenLink(link, pids)
        }
        if (url.startsWith(FILES_PREFIX)) return onOpenFiles(url.removePrefix(FILES_PREFIX))
        if (url == VOICE_PREFIX) return onOpenVoice()
        if (url == TERMINAL_PREFIX) return onOpenTerminal()
        // Written by the omarchy-edit shim: its reply FIFO (no spaces, made by mktemp) and the file.
        if (url.startsWith(EDIT_PREFIX)) {
            val (reply, path) = url.removePrefix(EDIT_PREFIX).split(' ', limit = 2).takeIf { it.size == 2 } ?: return
            return onEdit(path, proot.guestFile(reply)?.path ?: return)
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            val path = xdgOpenPath(url)
            val file = path?.let(proot::guestFile)
            if (path == null || file?.isFile != true) {
                Log.i(TAG, "ignoring non-URL ${LogText.url(url)}")
                return
            }
            return onOpenFile(path, file)
        }
        onOpenLink(url, emptyList())
    }

    /** The shims; /usr/local/bin precedes /usr/bin, so xdg-open wins over xdg-utils if that's installed. */
    fun managed(): List<Managed> {
        val bin = File(proot.rootfs, "usr/local/bin")
        return listOf(
            Managed.text(File(proot.rootfs, "usr/local/share/applications/$BROWSER_ENTRY"), Policy.Owned) { browserEntry() },
            Managed.text(File(proot.rootfs, "etc/xdg/mimeapps.list"), Policy.Seeded) { browserDefaults() },
            Managed.text(File(proot.rootfs, "usr/local/share/applications/$FOLDERS_ENTRY"), Policy.Owned) { foldersEntry() },
            Managed.text(File(proot.rootfs, "usr/local/share/applications/mimeapps.list"), Policy.Owned) { "[Default Applications]\ninode/directory=$FOLDERS_ENTRY\n" },
            Managed.text(File(bin, "xdg-open"), Policy.Owned, executable = true) {
                """
                #!/bin/sh
                # omalauncher: opens URLs in the default browser chosen in Linux, else the Android browser, an app's own links (vscode://) in that app, and asks where a file opens: in Files or Android's apps (see OpenBridge.kt)
                launch() {
                    for dir in "${'$'}{XDG_DATA_HOME:-${'$'}HOME/.local/share}/applications" /usr/local/share/applications /usr/share/applications; do
                        [ -f "${'$'}dir/${'$'}1" ] || continue
                        grep -qs '^Exec=' "${'$'}dir/${'$'}1" || return
                        grep -qs '^Terminal=true' "${'$'}dir/${'$'}1" && return
                        exec gio launch "${'$'}dir/${'$'}1" "${'$'}2"
                    done
                }
                case ${'$'}1 in
                http://* | https://*)
                    handler=${'$'}(xdg-mime query default "x-scheme-handler/${'$'}{1%%:*}" 2>/dev/null)
                    [ -z "${'$'}handler" ] || [ "${'$'}handler" = $BROWSER_ENTRY ] || launch "${'$'}handler" "${'$'}1"
                    pid=${'$'}${'$'} from=
                    while [ "${'$'}{pid:-0}" -gt 1 ]; do
                        from=${'$'}from${'$'}{from:+,}${'$'}pid up=
                        while read -r key value; do [ "${'$'}key" = PPid: ] && up=${'$'}value && break; done 2>/dev/null < "/proc/${'$'}pid/status"
                        pid=${'$'}up
                    done
                    set -- "$LINK_PREFIX${'$'}from ${'$'}1"
                    ;;
                /* | file:*)
                    type=${'$'}(gio info -a standard::content-type -- "${'$'}1" 2>/dev/null | sed -n 's/^ *standard::content-type: //p')
                    handler=${'$'}(xdg-mime query default "${'$'}type" 2>/dev/null)
                    [ -z "${'$'}handler" ] || [ "${'$'}handler" = $BROWSER_ENTRY ] || launch "${'$'}handler" "${'$'}1"
                    ;;
                *:*) command -v gio >/dev/null && exec gio open "${'$'}1" ;;
                *) set -- "${'$'}PWD/${'$'}1" ;;
                esac
                timeout 2 sh -c 'printf "%s\n" "${'$'}1" > $guestFifo' sh "${'$'}1"
                """.trimIndent() + "\n"
            },
            // npm's open package (DeepSeek Harness, agents' logins) runs its own copy of xdg-utils' xdg-open, which
            // skips BROWSER=xdg-open, so as not to call itself, and tries x-www-browser first.
            Managed.text(File(bin, "x-www-browser"), Policy.Owned, executable = true) {
                """
                #!/bin/sh
                # omalauncher: opens URLs in the Android browser, for scripts that look for a browser by this name
                exec xdg-open "${'$'}@"
                """.trimIndent() + "\n"
            },
            Managed.text(File(bin, FILES_COMMAND), Policy.Owned, executable = true) {
                """
                #!/bin/sh
                # omalauncher: opens the launcher's Files app, at a folder if given (see OpenBridge.kt)
                dir=${'$'}(realpath -- "${'$'}{1:-.}" 2>/dev/null) || dir=${'$'}PWD
                [ -d "${'$'}dir" ] || dir=${'$'}(dirname -- "${'$'}dir")
                timeout 2 sh -c 'printf "%s\n" "${'$'}1" > $guestFifo' sh "$FILES_PREFIX${'$'}dir"
                """.trimIndent() + "\n"
            },
            Managed.text(File(bin, VOICE_COMMAND), Policy.Owned, executable = true) {
                """
                #!/bin/sh
                # omalauncher: opens the launcher's voice screen, a spoken conversation with an agent (see OpenBridge.kt)
                timeout 2 sh -c 'printf "%s\n" "${'$'}1" > $guestFifo' sh "$VOICE_PREFIX"
                """.trimIndent() + "\n"
            },
            Managed.text(File(bin, OMATERMINAL_COMMAND), Policy.Owned, executable = true) {
                """
                #!/bin/sh
                # omalauncher: opens a new window of the launcher's own terminal (see OpenBridge.kt)
                timeout 2 sh -c 'printf "%s\n" "${'$'}1" > $guestFifo' sh "$TERMINAL_PREFIX"
                """.trimIndent() + "\n"
            },
            Managed.text(File(bin, EDIT_COMMAND), Policy.Owned, executable = true) {
                """
                #!/bin/sh
                # omalauncher: $EDIT_COMMAND, Linux's ${'$'}EDITOR: edits a file in the launcher's editor and waits
                # until it's closed. micro gets anything else (options, several files, a folder), files the
                # editor can't take (big, binary), and everything while the launcher doesn't answer (see OpenBridge.kt).
                [ ${'$'}# -eq 1 ] && [ ! -d "${'$'}1" ] || exec micro "${'$'}@"
                case ${'$'}1 in -* | +*) exec micro "${'$'}@" ;; esac
                file=${'$'}(realpath -m -- "${'$'}1") || exec micro "${'$'}@"
                reply=${'$'}(mktemp -u ${Proot.GUEST_RUNTIME_DIR}/edit.XXXXXX)
                mkfifo -m 600 "${'$'}reply" || exec micro "${'$'}@"
                trap 'rm -f "${'$'}reply"; exit 130' INT TERM HUP
                if timeout 2 sh -c 'printf "%s\n" "${'$'}1" > $guestFifo' sh "$EDIT_PREFIX${'$'}reply ${'$'}file"; then
                    read -r answer < "${'$'}reply"
                    rm -f "${'$'}reply"
                    [ "${'$'}answer" = micro ] && exec micro "${'$'}@"
                    exit 0
                fi
                rm -f "${'$'}reply"
                exec micro "${'$'}@"
                """.trimIndent() + "\n"
            },
        )
    }

    private companion object {
        const val LINK_PREFIX = "omarchy-link:"
        const val FILES_PREFIX = "omarchy-files:"
        const val EDIT_PREFIX = "omarchy-edit:"
        const val VOICE_PREFIX = "omarchy-voice:"
        const val TERMINAL_PREFIX = "omaterminal:"
    }
}

internal fun openedBy(link: String): Pair<List<Int>, String> = link.substringBefore(' ').split(',').mapNotNull { it.toIntOrNull() } to link.substringAfter(' ')

private const val BROWSER_ENTRY = LinuxDefaults.ANDROID

private val BROWSER_TYPES = listOf("x-scheme-handler/http", "x-scheme-handler/https", "text/html")

internal fun browserEntry() =
    """
    [Desktop Entry]
    Type=Application
    Name=Android browser
    Exec=/usr/local/bin/xdg-open %u
    NoDisplay=true
    MimeType=${BROWSER_TYPES.joinToString("") { "$it;" }}
    """.trimIndent() + "\n"

private const val FOLDERS_ENTRY = "omalauncher-folders.desktop"

internal fun foldersEntry() =
    """
    [Desktop Entry]
    Type=Application
    Name=Files
    Exec=/usr/local/bin/$FILES_COMMAND %f
    NoDisplay=true
    MimeType=inode/directory;
    """.trimIndent() + "\n"

internal fun browserDefaults() = (listOf("[Default Applications]") + BROWSER_TYPES.map { "$it=$BROWSER_ENTRY" }).joinToString("\n", postfix = "\n")

internal fun xdgOpenPath(target: String): String? {
    val path =
        when {
            target.startsWith("file:") -> decodeEscapes(target.removePrefix("file:").removePrefix("//").substringBefore('#').substringBefore('?'))
            target.startsWith("/") -> target
            else -> return null
        }
    return path.takeIf { it.startsWith("/") }
}

private fun decodeEscapes(path: String): String {
    val out = StringBuilder(path.length)
    val bytes = ByteArrayOutputStream()
    fun flush() {
        if (bytes.size() == 0) return
        out.append(bytes.toString(Charsets.UTF_8.name()))
        bytes.reset()
    }
    var at = 0
    while (at < path.length) {
        val hi = if (path[at] == '%' && at + 2 < path.length) path[at + 1].digitToIntOrNull(16) else null
        val lo = hi?.let { path[at + 2].digitToIntOrNull(16) }
        if (hi != null && lo != null) {
            bytes.write(hi * 16 + lo)
            at += 3
        } else {
            flush()
            out.append(path[at])
            at++
        }
    }
    flush()
    return out.toString()
}

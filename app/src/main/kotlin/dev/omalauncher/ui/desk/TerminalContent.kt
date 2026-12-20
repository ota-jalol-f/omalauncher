package dev.omalauncher.ui.desk

import android.content.Context
import android.graphics.drawable.Drawable
import android.view.KeyEvent
import android.view.View
import dev.omalauncher.Runtime
import dev.omalauncher.ui.terminal.NativeTerminalView
import dev.omalauncher.ui.terminal.TerminalColors
import dev.omalauncher.ui.terminal.TerminalWindows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class TerminalContent(
    context: Context,
    private val runtime: Runtime,
    private val scope: CoroutineScope,
    private val terminal: TerminalWindows.Window,
    override val icon: Drawable?,
    private var scalePercent: Int,
) : DeskContent {
    private val terminalView = NativeTerminalView(context)
    override val view: View get() = terminalView
    override val appKey get() = "t:" + terminal.name
    override val title get() = terminal.name
    override val scalable get() = true
    private val density = context.resources.displayMetrics.density
    private var facesLoaded = false
    private var window: DeskWindow? = null

    override fun attached(window: DeskWindow) {
        this.window = window
        val font = runtime.terminalFont
        terminalView.padPx = font.padPxOn(density)
        fitText()
        terminalView.colors = TerminalColors.from(runtime.themes.current?.colors.orEmpty())
        terminal.session?.let { terminalView.session = it }
        terminalView.onGrid = { _, _, _, _ -> start() }
        terminal.onEnd = { window.post { window.close() } }
        scope.launch {
            terminalView.faces = runtime.terminalWindows.faces(font.family)
            facesLoaded = true
            start()
        }
    }

    private fun fitText() {
        terminalView.emPx = runtime.terminalFont.emPxOn(density, scalePercent)
    }

    override fun setScale(percent: Int) {
        scalePercent = percent
        fitText()
    }

    private fun start() {
        if (terminal.session != null || !facesLoaded || terminalView.columns == 0) return
        terminalView.session =
            runCatching { runtime.terminalWindows.start(terminal, terminalView.columns, terminalView.rows, terminalView.cellWidth, terminalView.cellHeight) }
                .getOrElse {
                    runtime.terminalWindows.close(terminal)
                    window?.close()
                    return
                }
    }

    override fun focusChanged(focused: Boolean) {
        terminalView.keyboardFocus = focused
        if (focused) runtime.keyboard.target = terminalView
        terminalView.invalidate()
    }

    override fun key(event: KeyEvent): Boolean {
        runtime.keyboard.target = terminalView
        return runtime.keyboard.handle(event)
    }

    override fun text(value: CharSequence): Boolean {
        runtime.keyboard.target = terminalView
        runtime.keyboard.type(value)
        return true
    }

    override fun park(): (DeskScreen) -> DeskContent? {
        letGo()
        return { s -> if (terminal.ended) null else TerminalContent(s.context, runtime, scope, terminal, icon, scalePercent) }
    }

    private fun letGo() {
        if (runtime.keyboard.target === terminalView) runtime.keyboard.target = null
        terminal.onEnd = null
    }

    override fun closed() {
        letGo()
        runtime.terminalWindows.close(terminal)
    }
}

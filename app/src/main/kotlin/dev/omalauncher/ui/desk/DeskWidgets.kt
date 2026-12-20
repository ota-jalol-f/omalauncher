package dev.omalauncher.ui.desk

import android.annotation.SuppressLint
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowColumn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.omalauncher.theme.Palette
import dev.omalauncher.widgets.WidgetEngine
import dev.omalauncher.widgets.WidgetItem
import dev.omalauncher.widgets.render.WidgetContent

@SuppressLint("ViewConstructor")
class DeskWidgets(
    private val screen: DeskScreen,
) : FrameLayout(screen.ui) {
    private val engine get() = screen.host.runtime.widgets

    init {
        clipChildren = false
        addView(ComposeView(context).apply { setContent { Column() } }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    companion object {
        fun onHome(engine: WidgetEngine) = engine.pages.flatMap(engine::itemsOn).filterIsInstance<WidgetItem>().filter { !it.isFace }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun Column() {
        val hidden = screen.prefs.hiddenWidgets
        val wanted = onHome(engine).filter { it.key !in hidden }
        for (item in wanted) {
            DisposableEffect(item.key) {
                engine.shownOnDesk(item.key)
                onDispose { engine.goneFromDesk(item.key) }
            }
        }
        val shown = wanted.mapNotNull { item -> engine.instance(item.spec)?.let { inst -> inst.tileDp?.let { Triple(item, inst, it) } } }
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density * screen.style.scale, density.fontScale)) {
            FlowColumn(
                Modifier.fillMaxHeight().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                for ((item, inst, size) in shown) {
                    val cells = engine.layout.cell(item.key)?.let { it.w to it.h }?.let(engine.layout::wholeCells)
                    Box(Modifier.size(size.first.dp, size.second.dp).clip(RoundedCornerShape(16.dp)).background(Palette.glass)) {
                        WidgetContent(inst, Modifier.fillMaxSize(), cells)
                    }
                }
            }
        }
    }
}

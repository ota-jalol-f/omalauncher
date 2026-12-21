package dev.omalauncher.widgets.render

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTest {
    private val look = MarkdownLook(Color.Blue, Color.Gray, Color.LightGray)

    private fun styled(
        md: String,
        piece: String,
    ) = Markdown.render(md, look).let { s ->
        val at = s.text.indexOf(piece)
        assertTrue("'$piece' in '${s.text}'", at >= 0)
        s.spanStyles.filter { it.start <= at && it.end >= at + piece.length }.map { it.item }
    }

    @Test fun markersGoAndStylesStay() {
        val s = Markdown.render("# Menu\nThe **fish** is *fresh*, see `code` and [map](https://x.test).", look)
        assertEquals("Menu\nThe fish is fresh, see code and map.", s.text)
        assertTrue(styled("# Menu", "Menu").any { it.fontWeight == FontWeight.Bold })
        assertTrue(styled("The **fish** is", "fish").any { it.fontWeight == FontWeight.Bold })
        assertTrue(styled("is *fresh* now", "fresh").any { it.fontStyle == FontStyle.Italic })
        assertTrue(styled("see `code` ok", "code").any { it.fontFamily == FontFamily.Monospace })
        assertTrue(styled("[map](https://x.test)", "map").any { it.color == Color.Blue })
    }

    @Test fun listsQuotesAndCodeBlocks() {
        assertEquals("•  one\n•  two\n2. three", Markdown.render("- one\n* two\n2. three", look).text)
        assertEquals("▍ said", Markdown.render("> said", look).text)
        assertEquals("val x = **1**", Markdown.render("```kotlin\nval x = **1**\n```", look).text)
    }

    @Test fun snakeCaseAndHalfWrittenMarkersStayAsTheyAre() {
        assertEquals("a snake_case_name", Markdown.render("a snake_case_name", look).text)
        assertEquals("so **half", Markdown.render("so **half", look).text)
        assertEquals("2 * 3 * 4", Markdown.render("2 * 3 * 4", look).text)
    }

    @Test fun aLooseListReadsTightAndBlankLinesCollapse() {
        assertEquals("•  one\n•  two\n\nafter", Markdown.render("- one\n\n- two\n\n\n\nafter", look).text)
    }
}


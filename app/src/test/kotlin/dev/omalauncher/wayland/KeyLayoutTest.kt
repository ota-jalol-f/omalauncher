package dev.omalauncher.wayland

import dev.omalauncher.widgets.lang.KeyNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class KeyLayoutTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun american(
        code: Int,
        level: Int,
    ): Int = (' '..'~').firstOrNull { level < 2 && KeyNames.forChar(it) == (code to (level == 1)) }?.code ?: 0

    private fun with(changed: Map<Int, String>) = KeyLayout.of { code, level -> changed[code]?.getOrNull(level)?.code ?: american(code, level) }

    @Test fun americanKeysNeedNoSecondLayout() {
        assertFalse(KeyLayout.of(::american).foreign)
        assertFalse(KeyLayout.of { _, _ -> 0 }.foreign)
    }

    @Test fun russianKeysDo() {
        val russian = with(mapOf(16 to "йЙ", 3 to "2\""))
        assertTrue(russian.foreign)
        assertFalse(russian.deep)
        assertEquals(listOf('й'.code, 'Й'.code), russian.keys[16])
    }

    @Test fun altGrAddsLevels() {
        assertTrue(with(mapOf(16 to "qQ@")).deep)
    }

    @Test fun deadKeysBecomeDeadSymbols() {
        assertEquals("0xfe51", KeyLayout.keysym(KeyLayout.sym(0x00b4 or Int.MIN_VALUE)))
        assertEquals("U0439", KeyLayout.keysym('й'.code))
        assertEquals("NoSymbol", KeyLayout.keysym(0))
    }

    @Test fun secondGroupLandsOnTheSameKeys() {
        val base = "xkb_keymap {\nxkb_keycodes \"a\" {\n\tmaximum = 255;\n\t<AD01> = 24;\n\t<RALT> = 108;\n};\nxkb_types \"a\" {\n};\nxkb_symbols \"a\" {\n\tkey <AD01> { [ q, Q ] };\n};\n};"
        val keymap = Keymap(base, File(tmp.root, "keymaps"))
        val layout = KeyLayout(mapOf(16 to listOf('q'.code, 'Q'.code, '@'.code)))
        assertTrue(keymap.use(layout))
        assertFalse(keymap.use(layout))
        val text = keymap.file.readText()
        assertTrue(text.contains("key <AD01> { type[Group2]= \"OMA_LETTER\", symbols[Group2]= [ U0071, U0051, U0040 ] };"))
        assertTrue(text.contains("key <RALT> { symbols[Group2]= [ ISO_Level3_Shift ] };"))
    }
}

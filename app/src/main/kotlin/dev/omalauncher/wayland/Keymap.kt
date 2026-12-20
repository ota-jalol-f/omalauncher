package dev.omalauncher.wayland

import java.io.File

/** Spare keys bound to characters US keys can't type, the way wtype does it. */
class Keymap(
    base: String,
    private val dir: File,
) {
    private val keycodes: String
    private val types: String
    private val symbols: String
    private val rest: String
    private val names: Map<Int, String>
    private var layout: KeyLayout? = null

    private val bound = LinkedHashMap<Int, Int>(SLOTS, 0.75f, true)

    private var generation = 0

    init {
        dir.deleteRecursively()
        dir.mkdirs()
    }

    /** Clients parse the keymap as a C string. */
    var file: File = write(base)
        private set

    init {
        val keycodesEnd = base.indexOf("\n};", base.indexOf("xkb_keycodes"))
        val symbolsEnd = base.indexOf("\n};", base.indexOf("xkb_symbols"))
        val typesEnd = base.indexOf("\n};", base.indexOf("xkb_types"))
        require(keycodesEnd in 0 until typesEnd && typesEnd < symbolsEnd) { "unexpected keymap layout" }
        keycodes =
            base.substring(0, keycodesEnd).replace(Regex("maximum\\s*=\\s*\\d+;")) {
                "maximum = ${FIRST_SLOT + SLOTS - 1 + XKB_OFFSET};"
            }
        types = base.substring(keycodesEnd, typesEnd)
        symbols = base.substring(typesEnd, symbolsEnd)
        rest = base.substring(symbolsEnd)
        names = Regex("<(\\w+)>\\s*=\\s*(\\d+);").findAll(keycodes).associate { it.groupValues[2].toInt() - XKB_OFFSET to it.groupValues[1] }
    }

    fun use(layout: KeyLayout): Boolean {
        if (layout == this.layout) return false
        this.layout = layout
        file = write(render())
        return true
    }

    fun slotFor(codePoint: Int): Pair<Int, Boolean> {
        bound[codePoint]?.let { return FIRST_SLOT + it to false }
        val slot =
            if (bound.size < SLOTS) {
                bound.size
            } else {
                val oldest = bound.keys.first()
                bound.remove(oldest)!!
            }
        bound[codePoint] = slot
        file = write(render())
        return FIRST_SLOT + slot to true
    }

    private fun render() =
        buildString {
            append(keycodes)
            for (slot in bound.values) append("\n\t<OW$slot> = ${FIRST_SLOT + slot + XKB_OFFSET};")
            append(types)
            if (layout?.deep == true) append(DEEP_TYPES)
            append(symbols)
            layout?.let { second(it) }
            for ((cp, slot) in bound) append("\n\tkey <OW$slot> { [ U${"%04X".format(cp)} ] };")
            append(rest)
        }

    private fun StringBuilder.second(layout: KeyLayout) {
        for ((code, syms) in layout.keys) {
            val name = names[code] ?: continue
            val type = if (syms.size <= KeyLayout.PLAIN_LEVELS) "" else if (Character.isLetter(syms[0])) "type[Group2]= \"$DEEP_LETTER\", " else "type[Group2]= \"$DEEP_SIGN\", "
            append("\n\tkey <$name> { ${type}symbols[Group2]= [ ${syms.joinToString(transform = KeyLayout::keysym)} ] };")
        }
        val altGr = names[Keys.KEY_RIGHTALT]
        if (layout.deep && altGr != null) append("\n\tkey <$altGr> { symbols[Group2]= [ ISO_Level3_Shift ] };")
    }

    private fun write(text: String): File {
        val f = File(dir, "keymap-${generation++}.xkb")
        f.writeBytes(text.toByteArray() + 0)
        File(dir, "keymap-${generation - 2}.xkb").delete()
        return f
    }

    private companion object {
        /** Past evdev's KEY_MAX (0x2ff). */
        const val FIRST_SLOT = 0x300
        const val SLOTS = 32
        const val XKB_OFFSET = 8
        const val DEEP_SIGN = "OMA_SIGN"
        const val DEEP_LETTER = "OMA_LETTER"
        const val DEEP_LEVELS = "map[Shift]= 2; map[Mod5]= 3; map[Shift+Mod5]= 4;"
        const val DEEP_TYPES =
            "\n\ttype \"$DEEP_SIGN\" { modifiers= Shift+Mod5; $DEEP_LEVELS };" +
                "\n\ttype \"$DEEP_LETTER\" { modifiers= Shift+Lock+Mod5; $DEEP_LEVELS map[Lock]= 2; map[Lock+Mod5]= 3; map[Shift+Lock+Mod5]= 4; };"
    }
}

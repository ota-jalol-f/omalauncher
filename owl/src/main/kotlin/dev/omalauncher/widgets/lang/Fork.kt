package dev.omalauncher.widgets.lang

object Fork {
    const val STEP = 0.1

    val LEVEL = Compiler.LEVEL + STEP

    fun isForkLevel(owl: Double) = owl != Math.floor(owl)

    internal val SINCE: Map<String, Double> =
        listOf(WIDGET_TILE, TILE_LONG_PRESS, SPEECH_LANGUAGE, "android.speak", "speak", "stopSpeaking", "agent", "android.translate", "translate", "translation", "location(\"precise\")", "photo", "Markdown", "Column.follow").associateWith { 30.1 } +
            mapOf("privateApps" to 34.1, "appAction(\"widgets\")" to 34.1)

    fun name(owl: Double) = if (owl == Math.floor(owl)) owl.toInt().toString() else "%.1f".format(java.util.Locale.ROOT, owl)

    fun known(feature: String) = feature in SINCE
}

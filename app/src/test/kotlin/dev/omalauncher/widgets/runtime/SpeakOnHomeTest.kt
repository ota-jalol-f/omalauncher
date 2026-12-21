package dev.omalauncher.widgets.runtime

import dev.omalauncher.widgets.lang.Compiler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class SpeakOnHomeTest {
    private val spoken = ArrayList<String>()

    private val errors = ArrayList<String>()

    private var listened: LongRange? = null

    private val base = Proxy.newProxyInstance(Services::class.java.classLoader, arrayOf(Services::class.java)) { _, _, _ -> null } as Services

    private val services =
        object : Services by base {
            override fun listened(owner: Any) = listened

            override fun speak(
                owner: Any,
                text: String,
                language: String?,
                rate: Float?,
                voice: String?,
                throughPhone: Boolean,
            ) {
                spoken += if (throughPhone) "$text on the phone" else text
            }
        }

    private fun widget(how: String = "") = WidgetInstance(Compiler.compile("widget \"t\" {\n meta { owl: 30.1 }\n every frame { speak(\"hi\"$how) }\n Text { text: 1 } }"), services, { errors += it })

    @Test fun aTileOnHomeSpeaksOnItsOwnOnlyWhileItsMicIsOn() {
        val w = widget()
        w.frame(0.016)
        assertEquals(emptyList<String>(), spoken)
        assertTrue(errors.toString(), errors.single().contains("while this widget's microphone is on"))

        listened = 0L..Long.MAX_VALUE
        w.frame(0.016)
        assertEquals(listOf("hi"), spoken)

        listened = 0L..1L
        w.frame(0.016)
        assertEquals(listOf("hi"), spoken)
    }

    @Test fun throughThePhoneAsksForThePhonesOwnSpeaker() {
        listened = 0L..Long.MAX_VALUE
        widget(", {language: \"ru-RU\", through: \"phone\"}").frame(0.016)
        assertEquals(listOf("hi on the phone"), spoken)
        widget(", {through: \"ears\"}").frame(0.016)
        assertTrue(errors.toString(), errors.single().contains("through is \"phone\""))
    }
}


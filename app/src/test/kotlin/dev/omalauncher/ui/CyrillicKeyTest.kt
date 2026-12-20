package dev.omalauncher.ui

import dev.omalauncher.widgets.lang.KeyNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CyrillicKeyTest {
    @Test
    fun aRussianLetterIsTheKeyItSitsOn() {
        for ((russian, english) in listOf('с' to 'c', 'м' to 'v', 'ф' to 'a', 'я' to 'z', 'х' to '[', 'ю' to '.')) assertEquals(KeyNames.forChar(english), cyrillicKey(russian))
        assertEquals(KeyNames.forChar('C'), cyrillicKey('С'))
        assertNull(cyrillicKey('の'))
    }
}

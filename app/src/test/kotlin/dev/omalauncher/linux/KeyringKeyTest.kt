package dev.omalauncher.linux

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class KeyringKeyTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file by lazy { File(folder.root, "linux-keyring.key") }
    private val keyring by lazy { File(folder.root, "keyrings/login.keyring") }

    private fun key(unseal: (ByteArray) -> ByteArray? = { it.reversedArray() }) = KeyringKey(file, keyring, { it.reversedArray() }, unseal)

    @Test
    fun theKeyStaysTheSameAndIsKeptSealed() {
        val first = key().read()!!
        assertEquals(64, first.size)
        assertArrayEquals(first, key().read())
        assertFalse(first.contentEquals(file.readBytes()))
    }

    @Test
    fun aKeyThatCantBeReadIsNeitherReplacedNorForgotten() {
        key().read()
        val sealed = file.readBytes()
        assertNull(key(unseal = { null }).read())
        assertArrayEquals(sealed, file.readBytes())
    }

    @Test
    fun aKeyringWithoutItsKeyIsKeptAside() {
        keyring.parentFile!!.mkdirs()
        keyring.writeText("old")
        key().read()
        assertFalse(keyring.exists())
        assertTrue(keyring.parentFile!!.listFiles()!!.single().readText() == "old")
    }

    @Test
    fun linuxGetsAndroidsTheme() {
        assertTrue("color-scheme prefer-dark" in appearanceScript(dark = true))
        assertTrue("color-scheme prefer-light" in appearanceScript(dark = false))
    }
}

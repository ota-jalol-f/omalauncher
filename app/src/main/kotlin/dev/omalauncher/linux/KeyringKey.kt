package dev.omalauncher.linux

import android.util.Log
import dev.omalauncher.upgrade.writeAtomically
import dev.omalauncher.widgets.runtime.SecretBox
import java.io.File
import java.security.SecureRandom

class KeyringKey(
    private val file: File,
    private val keyring: File,
    private val seal: (ByteArray) -> ByteArray? = SecretBox::seal,
    private val unseal: (ByteArray) -> ByteArray? = SecretBox::unseal,
) {
    fun read(): ByteArray? {
        if (file.isFile) return unseal(file.readBytes())
        val key = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }.toByteArray()
        val sealed = seal(key) ?: return null
        if (keyring.isFile) {
            val aside = File(keyring.parentFile, "${keyring.name}.${System.currentTimeMillis()}")
            Log.w("keyring", "no key for the keyring found, kept as ${aside.name}")
            if (!keyring.renameTo(aside)) return null
        }
        writeAtomically(file, sealed)
        return key
    }
}

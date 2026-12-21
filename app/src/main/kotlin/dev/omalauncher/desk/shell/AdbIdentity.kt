package dev.omalauncher.desk.shell

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class AdbIdentity(context: Context) {
    private val dir = File(context.noBackupFilesDir, "desk-adb").apply { mkdirs() }
    private val privateFile = File(dir, "key")
    private val publicFile = File(dir, "key.pub")
    private val certFile = File(dir, "cert")

    val privateKey: PrivateKey
    val certificate: Certificate

    init {
        if (!privateFile.isFile || !publicFile.isFile || !certFile.isFile) create()
        val factory = KeyFactory.getInstance("RSA")
        privateKey = factory.generatePrivate(PKCS8EncodedKeySpec(privateFile.readBytes()))
        certificate = CertificateFactory.getInstance("X.509").generateCertificate(certFile.inputStream())
    }

    private fun create() {
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(2048)
        val pair = generator.generateKeyPair()
        privateFile.writeBytes(pair.private.encoded)
        publicFile.writeBytes(pair.public.encoded)
        certFile.writeBytes(selfSigned(pair.private, pair.public))
    }

    companion object {
        private val SHA256_RSA = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B)
        private val COMMON_NAME = byteArrayOf(0x55, 0x04, 0x03)

        private fun der(
            tag: Int,
            content: ByteArray,
        ): ByteArray {
            val out = ByteArrayOutputStream()
            out.write(tag)
            val n = content.size
            when {
                n < 0x80 -> out.write(n)
                n < 0x100 -> {
                    out.write(0x81)
                    out.write(n)
                }
                n < 0x10000 -> {
                    out.write(0x82)
                    out.write(n shr 8)
                    out.write(n and 0xFF)
                }
                else -> {
                    out.write(0x83)
                    out.write(n shr 16)
                    out.write((n shr 8) and 0xFF)
                    out.write(n and 0xFF)
                }
            }
            out.write(content)
            return out.toByteArray()
        }

        private fun seq(vararg parts: ByteArray) = der(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })

        private fun time(date: Date): ByteArray {
            val format = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }
            return der(0x18, format.format(date).toByteArray())
        }

        private fun name(cn: String) = seq(der(0x31, seq(der(0x06, COMMON_NAME), der(0x0C, cn.toByteArray()))))

        fun selfSigned(
            key: PrivateKey,
            public: PublicKey,
        ): ByteArray {
            val algorithm = seq(der(0x06, SHA256_RSA), byteArrayOf(0x05, 0x00))
            val now = System.currentTimeMillis()
            val tbs =
                seq(
                    der(0xA0, der(0x02, byteArrayOf(0x02))),
                    der(0x02, BigInteger.valueOf(now).toByteArray()),
                    algorithm,
                    name("omalauncher"),
                    seq(time(Date(now - 86_400_000L)), time(Date(now + 30L * 365 * 86_400_000L))),
                    name("omalauncher"),
                    public.encoded,
                )
            val signature = Signature.getInstance("SHA256withRSA").run {
                initSign(key)
                update(tbs)
                sign()
            }
            return seq(tbs, algorithm, der(0x03, byteArrayOf(0x00) + signature))
        }

        fun publicOf(context: Context): PublicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(File(File(context.noBackupFilesDir, "desk-adb"), "key.pub").readBytes()))
    }
}

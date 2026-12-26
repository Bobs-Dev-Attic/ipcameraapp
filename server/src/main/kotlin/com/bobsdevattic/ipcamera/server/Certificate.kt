package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.Pairing
import java.io.ByteArrayInputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

/**
 * The key and certificate that phones recognise this server by. They are made at the first start, and phones remember
 * the certificate itself, so nobody needs to vouch for it.
 */
class Identity private constructor(private val keys: KeyStore) {
    val fingerprint: String = Pairing.hash(keys.getCertificate(ALIAS).encoded)

    fun context(): SSLContext {
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        managers.init(keys, PASSWORD)
        return SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
    }

    companion object {
        private const val ALIAS = "server"

        /** The format insists on one. What protects the file is who may read its folder. */
        private val PASSWORD = "ipcamera".toCharArray()

        fun load(file: File): Identity {
            val keys = KeyStore.getInstance("PKCS12")
            if (file.exists()) {
                file.inputStream().use { keys.load(it, PASSWORD) }
            } else {
                val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
                keys.load(null, PASSWORD)
                keys.setKeyEntry(ALIAS, pair.private, PASSWORD, arrayOf(selfSigned(pair.public, pair.private)))
                file.outputStream().use { keys.store(it, PASSWORD) }
            }
            return Identity(keys)
        }

        /** Java can read certificates but has no public way to make one, so this writes the few fields itself. */
        fun selfSigned(public: PublicKey, private: PrivateKey, now: Instant = Instant.now()): X509Certificate {
            val algorithm = sequence(der(0x06, OID_ECDSA_SHA256))
            val name = sequence(der(0x31, sequence(der(0x06, OID_COMMON_NAME), der(0x0C, "IP Camera Server".toByteArray()))))
            val content = sequence(
                der(0xA0, der(0x02, byteArrayOf(2))),
                der(0x02, BigInteger(120, SecureRandom()).toByteArray()),
                algorithm,
                name,
                // A clock that is a little off must not matter.
                sequence(time(now.minusSeconds(DAY)), time(now.plusSeconds(20 * 365 * DAY))),
                name,
                public.encoded,
            )
            val signature = Signature.getInstance("SHA256withECDSA").run {
                initSign(private)
                update(content)
                sign()
            }
            val whole = sequence(content, algorithm, der(0x03, byteArrayOf(0) + signature))
            return CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(whole)) as X509Certificate
        }

        private const val DAY = 24 * 60 * 60L
        private val OID_ECDSA_SHA256 = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03, 0x02)
        private val OID_COMMON_NAME = byteArrayOf(0x55, 0x04, 0x03)
        private val TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'").withZone(ZoneOffset.UTC)

        /** The standard wants a short form with two digits for the year up to 2049. */
        private fun time(at: Instant): ByteArray {
            val text = TIME.format(at)
            return if (text < "2050") der(0x17, text.drop(2).toByteArray()) else der(0x18, text.toByteArray())
        }

        private fun sequence(vararg parts: ByteArray) = der(0x30, *parts)

        private fun der(tag: Int, vararg parts: ByteArray): ByteArray {
            val size = parts.sumOf { it.size }
            val length = when {
                size < 0x80 -> byteArrayOf(size.toByte())
                size < 0x100 -> byteArrayOf(0x81.toByte(), size.toByte())
                else -> byteArrayOf(0x82.toByte(), (size shr 8).toByte(), size.toByte())
            }
            return parts.fold(byteArrayOf(tag.toByte()) + length) { all, part -> all + part }
        }
    }
}

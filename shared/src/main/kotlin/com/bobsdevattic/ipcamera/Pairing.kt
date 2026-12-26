package com.bobsdevattic.ipcamera

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * How a phone and the server on the PC make sure of each other. The server shows a code, which the user types on the
 * phone. Neither sends it. Each proves to know it with a hash over the certificate it sees, so that someone in between,
 * who has another certificate, cannot pass for either.
 */
object Pairing {
    /** Without letters and digits that look alike. */
    private const val LETTERS = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

    /** Long enough that it cannot be guessed from a proof. */
    private const val LENGTH = 12
    private val random = SecureRandom()

    fun newCode(): String =
        (1..LENGTH).map { LETTERS[random.nextInt(LETTERS.length)] }.joinToString("").chunked(4).joinToString("-")

    /** The code as it was meant, however it was typed. */
    fun tidy(code: String): String = code.uppercase().filter { it.isLetterOrDigit() }

    fun isComplete(code: String): Boolean = tidy(code).length == LENGTH

    /** A key that cannot be guessed, in hex. */
    fun newToken(): String = ByteArray(32).also(random::nextBytes).hex()

    /** Proves that [who] knows [code] and sees the certificate with [fingerprint]. [extra] is protected as well. */
    fun proof(code: String, who: String, fingerprint: String, extra: String = ""): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(tidy(code).toByteArray(), "HmacSHA256"))
        return mac.doFinal("$who\n$fingerprint\n$extra".toByteArray()).hex()
    }

    fun hash(data: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(data).hex()

    /** Compares without telling, by the time it takes, how much was right. */
    fun same(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    const val PHONE = "phone"
    const val SERVER = "server"

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
}

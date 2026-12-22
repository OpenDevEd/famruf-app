package net.famruf.main

import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Status messages travel through Google (FCM). With a key, their content
 * (version, battery, fall detection, name) is sealed with AES-256-GCM, so
 * Google sees only that a message was sent. Key: SHA-256 of a label and the
 * shared call key (testing; plan D: a family key made on the phones).
 *
 * Pure Kotlin/JVM, no Android classes, so it is unit-tested.
 */
object SealedStatus {
    private const val LABEL = "famruf-status-v1:"
    private const val IV_BYTES = 12
    private val rng = SecureRandom()

    fun key(secret: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest((LABEL + secret).toByteArray())

    fun encode(fields: Map<String, String>): String =
        fields.entries.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }

    fun decode(s: String): Map<String, String> =
        if (s.isEmpty()) emptyMap() else s.split('&').associate { part ->
            val i = part.indexOf('=')
            dec(part.substring(0, i)) to dec(part.substring(i + 1))
        }

    fun seal(fields: Map<String, String>, key: ByteArray): String {
        val iv = ByteArray(IV_BYTES).also(rng::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        return Base64.getEncoder().encodeToString(iv + c.doFinal(encode(fields).toByteArray()))
    }

    /** Null if the data was changed or sealed with another key. */
    fun open(sealed: String, key: ByteArray): Map<String, String>? = runCatching {
        val all = Base64.getDecoder().decode(sealed)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, all, 0, IV_BYTES))
        decode(String(c.doFinal(all, IV_BYTES, all.size - IV_BYTES)))
    }.getOrNull()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = URLDecoder.decode(s, "UTF-8")
}

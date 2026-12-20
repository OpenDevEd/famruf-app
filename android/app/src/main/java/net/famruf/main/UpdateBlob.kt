package net.famruf.main

import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The encrypted self-update file: `FRU1` ‖ iv (16) ‖ AES-256-CTR(apk) ‖
 * HMAC-SHA256(`FRU1` ‖ iv ‖ ciphertext) (32). Encrypt-then-MAC, so the
 * whole file is authenticated before a single byte is decrypted, and both
 * passes stream (no 60 MB buffer). Written by tools/publish-update.py.
 *
 * The key is 64 bytes (hex in BuildConfig.UPDATE_KEY): the first 32 encrypt,
 * the last 32 authenticate. Pure JVM code, unit-tested.
 */
object UpdateBlob {
    private val MAGIC = "FRU1".toByteArray()
    private const val IV = 16
    private const val TAG = 32

    class Invalid(msg: String) : Exception(msg)

    /** Checks the file and writes the decrypted APK to [out]. Returns the tag (hex). */
    fun decrypt(blob: File, out: File, keyHex: String, expectedTagHex: String? = null): String {
        val key = hex(keyHex)
        if (key.size != 64) throw Invalid("update key must be 64 bytes")
        val encKey = SecretKeySpec(key, 0, 32, "AES")
        val macKey = SecretKeySpec(key, 32, 32, "HmacSHA256")
        val len = blob.length()
        if (len < MAGIC.size + IV + TAG) throw Invalid("file too short")
        val bodyLen = len - TAG

        // Pass 1: authenticate.
        val mac = Mac.getInstance("HmacSHA256").apply { init(macKey) }
        val header = ByteArray(MAGIC.size + IV)
        val stored = ByteArray(TAG)
        blob.inputStream().buffered().use { inp ->
            readFully(inp, header)
            if (!header.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) throw Invalid("not an update file")
            mac.update(header)
            copy(inp, bodyLen - header.size) { b, n -> mac.update(b, 0, n) }
            readFully(inp, stored)
        }
        val tag = mac.doFinal()
        if (!MessageDigest.isEqual(tag, stored)) throw Invalid("authentication failed (wrong key or damaged file)")
        val tagHex = tag.joinToString("") { "%02x".format(it) }
        if (expectedTagHex != null && !tagHex.equals(expectedTagHex, ignoreCase = true)) {
            throw Invalid("file does not match the announced update")
        }

        // Pass 2: decrypt.
        val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, encKey, IvParameterSpec(header.copyOfRange(MAGIC.size, header.size)))
        }
        blob.inputStream().buffered().use { inp ->
            readFully(inp, header)
            out.outputStream().buffered().use { o ->
                copy(inp, bodyLen - header.size) { b, n -> o.write(cipher.update(b, 0, n)) }
                cipher.doFinal().let { if (it.isNotEmpty()) o.write(it) }
            }
        }
        return tagHex
    }

    /** For tests: the same format, written from Kotlin. */
    fun encrypt(plain: ByteArray, keyHex: String, iv: ByteArray): ByteArray {
        val key = hex(keyHex)
        val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, 0, 32, "AES"), IvParameterSpec(iv))
        }
        val body = MAGIC + iv + cipher.doFinal(plain)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, 32, 32, "HmacSHA256")) }
        return body + mac.doFinal(body)
    }

    private fun copy(inp: InputStream, count: Long, sink: (ByteArray, Int) -> Unit) {
        val buf = ByteArray(64 * 1024)
        var left = count
        while (left > 0) {
            val n = inp.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) throw Invalid("file ended early")
            sink(buf, n)
            left -= n
        }
    }

    private fun readFully(inp: InputStream, b: ByteArray) {
        var off = 0
        while (off < b.size) {
            val n = inp.read(b, off, b.size - off)
            if (n < 0) throw Invalid("file ended early")
            off += n
        }
    }

    fun hex(s: String): ByteArray {
        val t = s.trim()
        require(t.length % 2 == 0) { "odd hex length" }
        return ByteArray(t.length / 2) { t.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }
}

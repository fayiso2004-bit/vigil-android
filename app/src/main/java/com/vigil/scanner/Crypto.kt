package com.vigil.scanner

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Signing exactly as written in CONTRACT.md. Checked against Python and openssl (see README). */
object Crypto {
    private val rnd = SecureRandom()
    private const val DIGITS = "0123456789abcdef"

    fun hex(b: ByteArray): String {
        val sb = StringBuilder(b.size * 2)
        for (x in b) {
            val v = x.toInt() and 0xFF
            sb.append(DIGITS[v shr 4]); sb.append(DIGITS[v and 15])
        }
        return sb.toString()
    }

    fun sha256(b: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(b))

    fun hmac(key: String, msg: String): String {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return hex(m.doFinal(msg.toByteArray(Charsets.UTF_8)))
    }

    fun randomHex(bytes: Int): String {
        val b = ByteArray(bytes); rnd.nextBytes(b); return hex(b)
    }

    fun nonce(): String = randomHex(8)

    fun sign(token: String, method: String, path: String, ts: String, nonce: String, body: ByteArray): String =
        hmac(token, method + "\n" + path + "\n" + ts + "\n" + nonce + "\n" + sha256(body))

    fun pairProof(code: String, fp: String, nonce: String, name: String): String =
        hmac(code, "pair\n" + fp + "\n" + nonce + "\n" + name)

    fun pinHash(pin: String, salt: String): String {
        val spec = PBEKeySpec(pin.toCharArray(), salt.toByteArray(Charsets.UTF_8), 20000, 256)
        return hex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded)
    }
}

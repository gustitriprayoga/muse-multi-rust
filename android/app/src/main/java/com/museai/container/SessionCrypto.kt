package com.museai.container

import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Format sesi terenkripsi: AES-GCM + PBKDF2. Tidak pernah menulis cookie plaintext. */
object SessionCrypto {
    private const val ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128

    fun encrypt(plaintext: String, passphrase: String): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val key = deriveKey(passphrase, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return JSONObject().apply {
            put("version", 1)
            put("kdf", "PBKDF2WithHmacSHA256")
            put("iterations", ITERATIONS)
            put("salt", java.util.Base64.getEncoder().encodeToString(salt))
            put("iv", java.util.Base64.getEncoder().encodeToString(iv))
            put("data", java.util.Base64.getEncoder().encodeToString(encrypted))
        }.toString()
    }

    /** null bila passphrase salah, file rusak, atau versi tidak dikenal. */
    fun decrypt(payload: String, passphrase: String): String? {
        return runCatching {
            val obj = JSONObject(payload)
            if (obj.optInt("version", -1) != 1) return null
            val salt = java.util.Base64.getDecoder().decode(obj.getString("salt"))
            val iv = java.util.Base64.getDecoder().decode(obj.getString("iv"))
            val data = java.util.Base64.getDecoder().decode(obj.getString("data"))
            val key = deriveKey(passphrase, salt)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(data), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun deriveKey(passphrase: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, ITERATIONS, KEY_BITS)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val bytes = factory.generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(bytes, "AES")
    }
}

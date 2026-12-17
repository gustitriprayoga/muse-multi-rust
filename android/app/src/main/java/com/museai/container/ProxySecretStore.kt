package com.museai.container

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Menyimpan password proxy terenkripsi dengan kunci Android Keystore.
 * Tidak ada password plaintext yang ditulis ke SharedPreferences.
 */
class ProxySecretStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun save(password: String) {
        if (password.isEmpty()) {
            prefs.edit().remove(KEY_ENC).apply()
            return
        }
        val encrypted = runCatching { SecretBox.encrypt(secretKey(), password) }.getOrNull()
        if (encrypted != null) {
            prefs.edit().putString(KEY_ENC, encrypted).apply()
        }
    }

    fun load(): String {
        val blob = prefs.getString(KEY_ENC, "").orEmpty()
        if (blob.isBlank()) return ""
        return runCatching { SecretBox.decrypt(secretKey(), blob) }.getOrNull().orEmpty()
    }

    fun clear() {
        prefs.edit().remove(KEY_ENC).apply()
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private const val PREFS = "muse_proxy_secret"
        private const val KEY_ENC = "proxyPasswordEnc"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val ALIAS = "muse_proxy_password_key"
    }
}
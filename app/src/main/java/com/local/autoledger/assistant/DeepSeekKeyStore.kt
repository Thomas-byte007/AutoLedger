package com.local.autoledger.assistant

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class DeepSeekKeyStore(context: Context) {
    private val prefs = context.getSharedPreferences("financial_assistant", Context.MODE_PRIVATE)

    fun isConfigured() = prefs.contains(ENTRY)

    fun save(value: String) {
        require(value.isNotBlank())
        val cipher = Cipher.getInstance(TRANSFORM)
        val key = store().getKey(ALIAS, null) as? SecretKey ?: KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
            .apply {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build())
            }.generateKey()
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == IV_BYTES)
        val encrypted = Base64.encodeToString(cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        check(prefs.edit().putString(ENTRY, encrypted).commit())
    }

    fun read(): String? {
        val encoded = prefs.getString(ENTRY, null) ?: return null
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        check(bytes.size > IV_BYTES)
        val key = store().getKey(ALIAS, null) as? SecretKey ?: error("Missing key encryption key")
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOf(IV_BYTES)))
        return cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).toString(Charsets.UTF_8)
    }

    fun clear() {
        check(prefs.edit().remove(ENTRY).commit())
    }

    private fun store() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val ALIAS = "financial_assistant_deepseek"
        const val ENTRY = "deepseek_key_encrypted"
        const val IV_BYTES = 12
    }
}

package com.elsa.ai.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Settings. Secrets are AES-GCM encrypted with a key held in Android Keystore. */
class Prefs(context: Context) {
    val store = context.applicationContext.getSharedPreferences("elsa", Context.MODE_PRIVATE)

    fun str(key: String, def: String = "") = store.getString(key, def) ?: def
    fun bool(key: String, def: Boolean = false) = store.getBoolean(key, def)
    fun put(key: String, value: String) = store.edit().putString(key, value).apply()
    fun put(key: String, value: Boolean) = store.edit().putBoolean(key, value).apply()

    val model get() = str("model", DEFAULT_MODEL)
    val language get() = str("language", "en-US")

    fun putSecret(key: String, value: String) {
        if (value.isEmpty()) { store.edit().remove(key).apply(); return }
        val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, secretKey()) }
        val packed = cipher.iv + cipher.doFinal(value.toByteArray())
        put(key, Base64.encodeToString(packed, Base64.NO_WRAP))
    }

    fun secret(key: String): String = try {
        val packed = Base64.decode(str(key), Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, packed, 0, 12))
        String(cipher.doFinal(packed, 12, packed.size - 12))
    } catch (e: Exception) { "" }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return gen.generateKey()
    }

    companion object {
        const val DEFAULT_MODEL = "gemini-3.8-flash"
        private const val ALIAS = "elsa_secrets"
        private const val TRANSFORM = "AES/GCM/NoPadding"
    }
}

package com.jepongdevxyz.devxyzmapper

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * On-device secret storage: AES-GCM with a key that never leaves the
 * Android Keystore. Ciphertext + IV live in private prefs; plaintext
 * (API key, winner proxy URL) is never logged, exported, or backed up
 * (allowBackup=false). Masked display only.
 */
class SecureStore(context: Context) {

    private val prefs = context.getSharedPreferences("mapper_secrets",
        Context.MODE_PRIVATE)

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val gen = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build())
        return gen.generateKey()
    }

    fun put(name: String, value: String) {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val ct = Base64.encodeToString(
            cipher.doFinal(value.toByteArray(Charsets.UTF_8)),
            Base64.NO_WRAP)
        prefs.edit().putString(name + "_iv", iv)
            .putString(name + "_ct", ct).apply()
    }

    fun get(name: String): String? {
        val iv = prefs.getString(name + "_iv", null) ?: return null
        val ct = prefs.getString(name + "_ct", null) ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(),
                GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(ct, Base64.NO_WRAP)),
                Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    fun has(name: String): Boolean = prefs.contains(name + "_ct")

    fun clear(name: String) {
        prefs.edit().remove(name + "_iv").remove(name + "_ct").apply()
    }

    companion object {
        private const val ALIAS = "devxyzmapper_secrets"
        private const val TRANSFORM = "AES/GCM/NoPadding"
        const val URN_KEY = "urn_key"
        const val WINNER_URL = "winner_url"
    }
}

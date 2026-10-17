// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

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
 * Where a destination keeps what it must not store in the clear: a refresh token, an account name (FR-SND-006).
 *
 * An interface so the destinations depend on a contract and not on how it is kept. [KeystoreSecretVault] is the app's.
 */
interface SecretVault {
    /** The value stored under [name], or null when there is none or it can no longer be decrypted. */
    fun read(name: String): String?

    /** Stores [value] under [name], replacing what was there. */
    fun write(name: String, value: String)

    /** Forgets [name]. Forgetting something that is not there is not an error. */
    fun delete(name: String)
}

/**
 * [SecretVault] backed by an AES-256-GCM key in the Android Keystore (ARD 14, ADR-0007's key custody).
 *
 * The key never leaves the Keystore. Each value is encrypted with a fresh IV and kept in a private preferences file as
 * `base64(iv) : base64(ciphertext)`. A value that fails to decrypt (the key was lost in a restore, or the file was copied
 * to another device) reads as absent, so the person is asked to sign in again rather than the app crashing.
 */
class KeystoreSecretVault(
    context: Context,
    private val keyAlias: String = KEY_ALIAS,
    preferencesName: String = PREFERENCES,
) : SecretVault {
    private val preferences = context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)

    override fun read(name: String): String? {
        val stored = preferences.getString(name, null) ?: return null
        val parts = stored.split(SEPARATOR)
        if (parts.size != 2) return null
        return runCatching {
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(create = false) ?: return null, GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrNull()
    }

    override fun write(name: String, value: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val body = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        preferences.edit().putString(name, "$iv$SEPARATOR$body").apply()
    }

    override fun delete(name: String) {
        preferences.edit().remove(name).apply()
    }

    private fun key(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (store.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        if (!create) return null
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_BITS)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        const val KEY_ALIAS = "openscanner.secret-vault.v1"
        const val PREFERENCES = "os_secret_vault"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BITS = 256
        private const val TAG_BITS = 128
        private const val SEPARATOR = ":"
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Where a destination keeps what it must not store in the clear: a refresh token, an account name (FR-SND-006).
 *
 * An interface so the destinations depend on a contract and not on how it is kept. [KeystoreSecretVault] is the app's. A
 * later key store (phase 2.2's Tink-backed `SecretStore`) can replace it behind this same interface.
 */
interface SecretVault {
    /** The value stored under [name], or null when there is none or it can no longer be decrypted. */
    fun read(name: String): String?

    /** Stores [value] under [name], replacing what was there. */
    fun write(name: String, value: String)

    /** Forgets [name]. Forgetting something that is not there is not an error. */
    fun delete(name: String)
}

/** One value sealed with AES-GCM: the IV it was sealed under, and the ciphertext with its authentication tag. */
class SealedValue(val iv: ByteArray, val ciphertext: ByteArray)

/**
 * The cipher a vault seals its values with. The app's is Keystore-backed ([KeystoreSecretCipher]); a host test uses a software
 * AES-GCM key, which is the same algorithm, so the envelope and the failure rules are tested without a device.
 */
interface SecretCipher {
    /** Seals [plain] under a fresh IV. Throws when no key can be made, which the caller reports rather than hides. */
    fun seal(plain: ByteArray): SealedValue

    /** The plain bytes of [sealed], or null when the key is gone or the value does not authenticate (it was altered or sealed under another key). */
    fun open(sealed: SealedValue): ByteArray?
}

/** Where sealed text is kept between runs: a preferences file in the app, a map in a test. */
interface TextStore {
    fun get(name: String): String?

    fun put(name: String, value: String)

    fun remove(name: String)
}

/**
 * The stored form of one sealed value: `base64(iv):base64(ciphertext)`.
 *
 * A value in any other form, or with an IV of the wrong length, reads as absent rather than as an error, so a damaged or foreign
 * entry makes the person sign in again instead of crashing the app.
 */
object SecretEnvelope {
    /** AES-GCM's standard IV length, which the Keystore and the software cipher both use. */
    const val IV_BYTES = 12

    private const val SEPARATOR = ":"
    private val encoder = Base64.getEncoder()
    private val decoder = Base64.getDecoder()

    fun format(sealed: SealedValue): String =
        encoder.encodeToString(sealed.iv) + SEPARATOR + encoder.encodeToString(sealed.ciphertext)

    fun parse(stored: String): SealedValue? {
        val parts = stored.split(SEPARATOR)
        if (parts.size != 2) return null
        val sealed = runCatching { SealedValue(decoder.decode(parts[0]), decoder.decode(parts[1])) }.getOrNull() ?: return null
        return sealed.takeIf { it.iv.size == IV_BYTES && it.ciphertext.isNotEmpty() }
    }
}

/**
 * A [SecretVault] over a [TextStore] and a [SecretCipher]: the envelope format and the rules that go with it, with no platform
 * code of its own, so every rule here is tested on the host.
 */
class EnvelopeSecretVault(
    private val store: TextStore,
    private val cipher: SecretCipher,
) : SecretVault {
    override fun read(name: String): String? {
        val stored = store.get(name) ?: return null
        val sealed = SecretEnvelope.parse(stored) ?: return null
        return cipher.open(sealed)?.toString(Charsets.UTF_8)
    }

    override fun write(name: String, value: String) {
        store.put(name, SecretEnvelope.format(cipher.seal(value.toByteArray(Charsets.UTF_8))))
    }

    override fun delete(name: String) {
        store.remove(name)
    }
}

/** [TextStore] over an app preferences file. The file is private to the app. */
class SharedPreferencesTextStore(private val preferences: SharedPreferences) : TextStore {
    override fun get(name: String): String? = preferences.getString(name, null)

    override fun put(name: String, value: String) {
        preferences.edit().putString(name, value).apply()
    }

    override fun remove(name: String) {
        preferences.edit().remove(name).apply()
    }
}

/**
 * AES-256-GCM under a key in the Android Keystore (ARD 14, ADR-0007's key custody). The key never leaves the Keystore; it is made
 * the first time a value is sealed. A value whose key is gone (a restore, a copied file) does not open, and reads as absent.
 */
class KeystoreSecretCipher(private val keyAlias: String) : SecretCipher {
    override fun seal(plain: ByteArray): SealedValue {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, checkNotNull(key(create = true)) { "The Keystore did not make a key" })
        return SealedValue(cipher.iv, cipher.doFinal(plain))
    }

    override fun open(sealed: SealedValue): ByteArray? {
        val key = key(create = false) ?: return null
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed.iv))
            cipher.doFinal(sealed.ciphertext)
        } catch (failure: GeneralSecurityException) {
            null
        }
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

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BITS = 256
        const val TAG_BITS = 128
    }
}

/** The app's [SecretVault]: [EnvelopeSecretVault] over a private preferences file and a Keystore key. */
class KeystoreSecretVault(
    context: Context,
    keyAlias: String = KEY_ALIAS,
    preferencesName: String = PREFERENCES,
) : SecretVault by EnvelopeSecretVault(
    SharedPreferencesTextStore(context.applicationContext.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)),
    KeystoreSecretCipher(keyAlias),
) {
    companion object {
        const val KEY_ALIAS = "openscanner.secret-vault.v1"
        const val PREFERENCES = "os_secret_vault"
    }
}

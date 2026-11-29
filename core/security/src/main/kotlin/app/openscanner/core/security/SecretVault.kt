// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.content.edit
import java.io.IOException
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
    /**
     * Seals [plain] under a fresh IV, with [associatedData] bound to it: the value then opens only with the same data
     * again. Throws when no key can be made, which the caller reports rather than hides.
     */
    fun seal(plain: ByteArray, associatedData: ByteArray): SealedValue

    /**
     * The plain bytes of [sealed], or null when the key is gone, the value does not authenticate under
     * [associatedData] (it was altered, moved, or sealed under another key), or the Keystore cannot be asked.
     */
    fun open(sealed: SealedValue, associatedData: ByteArray): ByteArray?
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
        cipher.open(sealed, nameBytes(name))?.let { return it.toString(Charsets.UTF_8) }
        // A value sealed before the name was bound to it opens with no associated data. It is sealed again under the
        // name here, so a token copied into another destination's slot stops opening, and the weaker form is not kept.
        // A re-seal that fails leaves the old form in place, which still reads.
        val legacy = cipher.open(sealed, NO_ASSOCIATED_DATA)?.toString(Charsets.UTF_8) ?: return null
        runCatching { write(name, legacy) }
        return legacy
    }

    override fun write(name: String, value: String) {
        store.put(name, SecretEnvelope.format(cipher.seal(value.toByteArray(Charsets.UTF_8), nameBytes(name))))
    }

    override fun delete(name: String) {
        store.remove(name)
    }

    private companion object {
        val NO_ASSOCIATED_DATA = ByteArray(0)

        fun nameBytes(name: String): ByteArray = name.toByteArray(Charsets.UTF_8)
    }
}

/** [TextStore] over an app preferences file. The file is private to the app. */
class SharedPreferencesTextStore(private val preferences: SharedPreferences) : TextStore {
    override fun get(name: String): String? = preferences.getString(name, null)

    override fun put(name: String, value: String) {
        // Written through before returning: a service that rotates its refresh token (Box) invalidates the old one as soon as
        // it hands out the new, so a new token still waiting in memory when the process dies would sign the person out.
        preferences.edit(commit = true) { putString(name, value) }
    }

    override fun remove(name: String) {
        preferences.edit { remove(name) }
    }
}

/**
 * AES-256-GCM under a key in the Android Keystore (ARD 14, ADR-0007's key custody). The key never leaves the Keystore; it is made
 * the first time a value is sealed. A value whose key is gone (a restore, a copied file) does not open, and reads as absent.
 */
class KeystoreSecretCipher(private val keyAlias: String) : SecretCipher {
    /**
     * The key once found or made. Loading the AndroidKeyStore is a binder round trip to keystore2, and every vault read and
     * seal went through it again. Forgotten when a use of it fails, so a key that has gone is looked up afresh.
     */
    @Volatile
    private var cached: SecretKey? = null

    override fun seal(plain: ByteArray, associatedData: ByteArray): SealedValue {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        try {
            cipher.init(Cipher.ENCRYPT_MODE, checkNotNull(key(create = true)) { "The Keystore did not make a key" })
        } catch (failure: GeneralSecurityException) {
            cached = null
            throw failure
        }
        if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
        return SealedValue(cipher.iv, cipher.doFinal(plain))
    }

    override fun open(sealed: SealedValue, associatedData: ByteArray): ByteArray? {
        // A Keystore failure reads as absent, the same as a missing key: the caller asks the person again, not crashes.
        return try {
            val key = key(create = false) ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed.iv))
            if (associatedData.isNotEmpty()) cipher.updateAAD(associatedData)
            cipher.doFinal(sealed.ciphertext)
        } catch (failure: GeneralSecurityException) {
            // A value that does not authenticate also lands here, and the key is fine then; looking it up again is only a
            // little work, and it is the safe side when the key itself was the cause.
            cached = null
            null
        } catch (failure: IOException) {
            null
        } catch (failure: RuntimeException) {
            // Some devices report a failing Keystore as a runtime exception (a ProviderException), not as a GeneralSecurityException.
            // It reads as absent too, so a secret whose key cannot be used is asked for again rather than crashing the caller.
            cached = null
            null
        }
    }

    private fun key(create: Boolean): SecretKey? {
        cached?.let { return it }
        return loadKey(create)?.also { cached = it }
    }

    private fun loadKey(create: Boolean): SecretKey? = synchronized(KEY_LOCK) {
        // Two first seals must not each make a key under the same alias: the second would orphan the value sealed first.
        val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = store.getKey(keyAlias, null) as? SecretKey
        when {
            existing != null -> {
                existing
            }

            !create -> {
                null
            }

            else -> {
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
                generator.generateKey()
            }
        }
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val KEY_BITS = 256
        const val TAG_BITS = 128
        val KEY_LOCK = Any()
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

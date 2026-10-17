// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.secrets

import android.content.Context
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.AeadKeyTemplates
import com.google.crypto.tink.integration.android.AndroidKeysetManager

/**
 * The app's secrets AEAD: a Tink AES-256-GCM keyset, wrapped by an Android Keystore master key (ADR-0007).
 *
 * The keyset itself is stored in a SharedPreferences file, but only as ciphertext under the Keystore key, whose
 * material never leaves the Keystore. Copying the preferences file to another device, or reading it on this device
 * without the Keystore, yields nothing usable. The first call makes both the master key and the keyset; later calls
 * reuse them.
 *
 * Tink's Android keyset manager asks for a hardware-backed master key where the device offers one. It does not request
 * a StrongBox key; this build does not either (ADR-0007 names StrongBox when available, which Tink 1.23 does not expose).
 *
 * This runs only on a device or emulator, because the Keystore does not exist on the JVM. Its behaviour is checked in
 * `KeystoreSecretAeadDeviceTest`, which is not run in this build's host lane.
 */
object KeystoreSecretAead {
    /** The SharedPreferences file that holds the wrapped keyset. Excluded from backup by `dataExtractionRules`. */
    const val KEYSET_PREFS = "os_secrets_keyset_prefs"

    /** The name of the keyset inside [KEYSET_PREFS]. */
    const val KEYSET_NAME = "os_secrets_keyset"

    /** The Keystore alias of the master key that wraps the keyset. */
    const val MASTER_KEY_URI = "android-keystore://os_secrets_master_key"

    /**
     * The same AEAD, made on the first call that encrypts or decrypts rather than when this is called.
     *
     * The app's cold start builds the secret store but does not read a secret, and the Keystore is not free to open, so
     * the store takes this and the keyset is only touched when a secret is.
     */
    fun deferred(context: Context): Aead = object : Aead {
        private val aead by lazy { create(context) }

        override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray =
            aead.encrypt(plaintext, associatedData)

        override fun decrypt(ciphertext: ByteArray, associatedData: ByteArray): ByteArray =
            aead.decrypt(ciphertext, associatedData)
    }

    /** Returns the AEAD for the app's secrets, creating the keyset on first use. */
    fun create(context: Context): Aead {
        AeadConfig.register()
        val keyset: KeysetHandle = AndroidKeysetManager.Builder()
            .withSharedPref(context.applicationContext, KEYSET_NAME, KEYSET_PREFS)
            .withKeyTemplate(AeadKeyTemplates.AES256_GCM)
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
        return keyset.getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.secrets

import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.GeneralSecurityException

/**
 * The Keystore-wrapped secrets AEAD, on a device (ADR-0007). **Device lane: written in this phase, not run here.** The host lane
 * cannot open the Android Keystore, so the claims about the wrapping are checked on the emulator or the owner's phone.
 *
 * What is checked: a value sealed by one instance opens in a later one (the keyset survives the process), the keyset's
 * preferences file does not hold the key in clear, and a store under one keyset cannot be read after the keyset is removed.
 *
 * These tests clear the keyset, so the app's stored PIN becomes unreadable: run them on a debug build, where it can be set up again.
 */
@RunWith(AndroidJUnit4::class)
class KeystoreSecretAeadDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val plaintext = "device-secret-7d1e".encodeToByteArray()

    @Before
    fun clean() {
        context.getSharedPreferences(KeystoreSecretAead.KEYSET_PREFS, android.content.Context.MODE_PRIVATE).edit(commit = true) { clear() }
    }

    @After
    fun tidy() {
        context.getSharedPreferences(KeystoreSecretAead.KEYSET_PREFS, android.content.Context.MODE_PRIVATE).edit(commit = true) { clear() }
    }

    @Test
    fun aValueSealedByOneInstanceOpensInALaterOne() {
        val sealed = KeystoreSecretAead.create(context).encrypt(plaintext, AAD)
        val opened = KeystoreSecretAead.create(context).decrypt(sealed, AAD)
        assertArrayEquals(plaintext, opened)
    }

    @Test
    fun theKeysetIsWrappedAndNotPlaintext() {
        KeystoreSecretAead.create(context)
        val xml = File(context.applicationInfo.dataDir, "shared_prefs/${KeystoreSecretAead.KEYSET_PREFS}.xml").readText()
        // The key's type name would sit in clear in the file if the keyset were stored unwrapped by the Keystore key.
        assertFalse(xml.contains("AesGcmKey"))
    }

    @Test
    fun aSecretStoreCannotBeReadAfterTheKeysetIsRemoved() = runBlocking {
        val file = File(context.noBackupFilesDir, "device-secrets-test.json")
        file.delete()
        val store = SecretStore(KeystoreSecretAead.create(context), file)
        store.put("k", plaintext)
        context.getSharedPreferences(KeystoreSecretAead.KEYSET_PREFS, android.content.Context.MODE_PRIVATE).edit(commit = true) { clear() }
        assertThrows(SecretTamperedException::class.java) {
            runBlocking { SecretStore(KeystoreSecretAead.create(context), file).get("k") }
        }
        file.delete()
    }

    private companion object {
        val AAD = "device-test".encodeToByteArray()
    }
}

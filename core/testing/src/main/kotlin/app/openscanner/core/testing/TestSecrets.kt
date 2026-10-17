// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import app.openscanner.core.security.secrets.SealedText
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.AeadKeyTemplates

/**
 * A fresh Tink AES-256-GCM primitive, for tests. It is the primitive the app gets from its Keystore-wrapped keyset, without the
 * wrapping, which needs a device. Each call makes a new key, so two calls cannot read each other's values.
 */
fun testAead(): Aead {
    AeadConfig.register()
    return KeysetHandle.generateNew(AeadKeyTemplates.AES256_GCM).getPrimitive(RegistryConfiguration.get(), Aead::class.java)
}

/** A [SealedText] under a fresh test key, for a test that builds the barcode history or any other sealed-text store. */
fun testSealedText(): SealedText = SealedText(testAead())

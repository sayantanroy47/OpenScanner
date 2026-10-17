// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.secrets

import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeysetHandle
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.aead.AeadKeyTemplates

/**
 * A Tink AES-256-GCM primitive with a fresh key, for host tests.
 *
 * It is the same primitive the app gets from the Keystore-wrapped keyset, minus the wrapping, which needs a device. Each call
 * makes a new key, so two calls cannot read each other's ciphertext.
 */
object TestAead {
    fun create(): Aead {
        AeadConfig.register()
        return KeysetHandle.generateNew(AeadKeyTemplates.AES256_GCM).getPrimitive(RegistryConfiguration.get(), Aead::class.java)
    }
}

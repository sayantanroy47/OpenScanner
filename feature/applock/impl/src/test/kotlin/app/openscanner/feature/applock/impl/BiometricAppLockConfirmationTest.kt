// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.applock.impl

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test

/**
 * The confirmation before a signature is used (M3 3.4, FR-SIG-002): it is offered only while the app lock is set and a strong biometric
 * is usable. Without a lock there is nothing to confirm with, so the setting that asks for it is off.
 */
class BiometricAppLockConfirmationTest {
    @Test
    fun a_confirmation_is_available_only_with_a_lock_set_and_a_usable_biometric() = runBlocking {
        assertThat(BiometricAppLockConfirmation({ true }, { true }).isAvailable()).isTrue()
        assertThat(BiometricAppLockConfirmation({ true }, { false }).isAvailable()).isFalse()
        assertThat(BiometricAppLockConfirmation({ false }, { true }).isAvailable()).isFalse()
        assertThat(BiometricAppLockConfirmation({ false }, { false }).isAvailable()).isFalse()
    }

    @Test
    fun the_lock_and_the_biometric_are_read_on_every_check_not_once() = runBlocking {
        var lock = false
        var biometric = false
        val confirmation = BiometricAppLockConfirmation({ lock }, { biometric })
        assertThat(confirmation.isAvailable()).isFalse()
        // The person sets up the lock and enrols a finger: the next check sees both, with no restart.
        lock = true
        biometric = true
        assertThat(confirmation.isAvailable()).isTrue()
        // Removing the lock takes the confirmation away again.
        lock = false
        assertThat(confirmation.isAvailable()).isFalse()
    }
}

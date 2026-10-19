// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.security.SecureRandom

class AutomationGuardTest {
    private val stored = "stored-key-value-of-some-length-0123456789"

    @Test
    fun switch_off_refuses_everything_even_with_the_permission_or_the_right_key() {
        assertThat(AutomationGuard.decide(enabled = false, permissionEnforced = true, suppliedKey = null, storedKey = stored))
            .isEqualTo(GuardDecision.Disabled)
        assertThat(AutomationGuard.decide(enabled = false, permissionEnforced = false, suppliedKey = stored, storedKey = stored))
            .isEqualTo(GuardDecision.Disabled)
    }

    @Test
    fun the_permission_path_is_allowed_without_a_key() {
        assertThat(AutomationGuard.decide(enabled = true, permissionEnforced = true, suppliedKey = null, storedKey = null))
            .isEqualTo(GuardDecision.Allowed(AuthPath.PERMISSION))
    }

    @Test
    fun the_right_key_is_allowed() {
        assertThat(AutomationGuard.decide(enabled = true, permissionEnforced = false, suppliedKey = stored, storedKey = stored))
            .isEqualTo(GuardDecision.Allowed(AuthPath.KEY))
    }

    @Test
    fun a_wrong_key_a_missing_key_and_an_empty_key_are_refused() {
        assertThat(AutomationGuard.decide(enabled = true, permissionEnforced = false, suppliedKey = "wrong", storedKey = stored))
            .isEqualTo(GuardDecision.Refused)
        assertThat(AutomationGuard.decide(enabled = true, permissionEnforced = false, suppliedKey = null, storedKey = stored))
            .isEqualTo(GuardDecision.Refused)
        assertThat(AutomationGuard.decide(enabled = true, permissionEnforced = false, suppliedKey = "", storedKey = stored))
            .isEqualTo(GuardDecision.Refused)
    }

    @Test
    fun no_stored_key_refuses_every_key() {
        assertThat(AutomationGuard.decide(enabled = true, permissionEnforced = false, suppliedKey = stored, storedKey = null))
            .isEqualTo(GuardDecision.Refused)
    }

    @Test
    fun a_key_that_differs_only_in_length_is_refused() {
        assertThat(AutomationGuard.sameSecret(stored, stored + "x")).isFalse()
        assertThat(AutomationGuard.sameSecret(stored, stored)).isTrue()
    }

    @Test
    fun a_generated_key_is_43_base64url_characters_of_32_bytes() {
        val key = AutomationKey.generate(SecureRandom())
        assertThat(key).hasLength(43)
        assertThat(key).matches("[A-Za-z0-9_-]{43}")
        assertThat(AutomationKey.isWellFormed(key)).isTrue()
    }

    @Test
    fun two_generated_keys_differ() {
        val random = SecureRandom()
        assertThat(AutomationKey.generate(random)).isNotEqualTo(AutomationKey.generate(random))
    }

    @Test
    fun a_stored_value_of_the_wrong_shape_is_not_a_key() {
        assertThat(AutomationKey.isWellFormed("short")).isFalse()
        assertThat(AutomationKey.isWellFormed("!".repeat(43))).isFalse()
    }
}

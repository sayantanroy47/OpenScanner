// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.destinations.drive

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The redirect only writes down what came back, and only for a sign-in this app started. */
class DriveRedirectTest {
    private val vault = InMemorySecretVault().apply {
        write(DriveVaultNames.PENDING_VERIFIER, "v".repeat(64))
        write(DriveVaultNames.PENDING_STATE, "state-1")
    }

    @Test
    fun `the code and state are recorded`() {
        val redirect = "com.googleusercontent.apps.1-a:/oauth2redirect?state=state-1&code=abc"

        val recorded = DriveRedirect.record(redirect, vault)

        assertThat(recorded).isTrue()
        assertThat(vault.read(DriveVaultNames.PENDING_CODE)).isEqualTo("abc")
        assertThat(vault.read(DriveVaultNames.PENDING_RETURNED_STATE)).isEqualTo("state-1")
    }

    @Test
    fun `a percent encoded code is decoded`() {
        DriveRedirect.record("x:/oauth2redirect?code=4%2F0AbCd&state=state-1&scope=https%3A%2F%2Fx.example", vault)

        assertThat(vault.read(DriveVaultNames.PENDING_CODE)).isEqualTo("4/0AbCd")
    }

    @Test
    fun `an error is recorded instead of a code`() {
        val recorded = DriveRedirect.record("x:/oauth2redirect?error=access_denied&state=state-1", vault)

        assertThat(recorded).isTrue()
        assertThat(vault.read(DriveVaultNames.PENDING_ERROR)).isEqualTo("access_denied")
        assertThat(vault.read(DriveVaultNames.PENDING_CODE)).isNull()
    }

    @Test
    fun `a redirect with no sign-in in progress is ignored`() {
        val empty = InMemorySecretVault()

        val recorded = DriveRedirect.record("x:/oauth2redirect?state=s&code=c", empty)

        assertThat(recorded).isFalse()
        assertThat(empty.values).isEmpty()
    }

    @Test
    fun `a redirect without a code or without a state records nothing`() {
        assertThat(DriveRedirect.record("x:/oauth2redirect?state=state-1", vault)).isFalse()
        assertThat(DriveRedirect.record("x:/oauth2redirect?code=abc", vault)).isFalse()
        assertThat(DriveRedirect.record("x:/oauth2redirect", vault)).isFalse()
        assertThat(vault.read(DriveVaultNames.PENDING_CODE)).isNull()
    }
}

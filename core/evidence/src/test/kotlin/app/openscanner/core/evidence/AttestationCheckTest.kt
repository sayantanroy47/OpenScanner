// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.evidence

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Base64

/** The evidence key's certificate chain checked against Google's attestation roots (M1 1.23-01). */
class AttestationCheckTest {
    private fun pem(der: ByteArray) =
        "-----BEGIN CERTIFICATE-----\n" + Base64.getMimeEncoder().encodeToString(der) + "\n-----END CERTIFICATE-----\n"

    @Test
    fun the_shipped_google_roots_load_and_are_self_signed() {
        val roots = AttestationCheck.googleRoots

        assertThat(roots).hasSize(2)
        roots.forEach { root -> root.verify(root.publicKey) }
    }

    @Test
    fun a_chain_that_is_a_google_root_is_vouched_for() {
        // The smallest chain that reaches a root is the root itself; its own key is then the signing key.
        val root = AttestationCheck.googleRoots.first()

        val result = AttestationCheck.check(pem(root.encoded), root.publicKey.encoded)

        assertThat(result).isEqualTo(AttestationCheck.Result.GOOGLE_ROOT)
    }

    @Test
    fun no_chain_a_broken_chain_and_a_chain_for_another_key_are_each_said_as_such() {
        val root = AttestationCheck.googleRoots.first()

        val garbage = "-----BEGIN CERTIFICATE-----
AAAA
-----END CERTIFICATE-----
"
        assertThat(AttestationCheck.check(garbage, ByteArray(4)))
        assertThat(AttestationCheck.check("-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----\n", ByteArray(4)))
            .isEqualTo(AttestationCheck.Result.INVALID)
        assertThat(AttestationCheck.check(pem(root.encoded), ByteArray(4))).isEqualTo(AttestationCheck.Result.INVALID)
        // Two roots in a row: the first is not signed by the second, so the links do not hold.
        val both = AttestationCheck.googleRoots
        assertThat(AttestationCheck.check(pem(both[0].encoded) + pem(both[1].encoded), both[0].publicKey.encoded))
            .isEqualTo(AttestationCheck.Result.INVALID)
    }
}

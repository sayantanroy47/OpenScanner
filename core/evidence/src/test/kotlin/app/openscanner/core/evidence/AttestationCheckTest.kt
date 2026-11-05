// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.evidence

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Base64
import java.util.Date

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

        assertThat(AttestationCheck.check("", ByteArray(4))).isEqualTo(AttestationCheck.Result.NONE)
        val garbage = "-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----\n"
        assertThat(AttestationCheck.check(garbage, ByteArray(4))).isEqualTo(AttestationCheck.Result.INVALID)
        assertThat(AttestationCheck.check(pem(root.encoded), ByteArray(4))).isEqualTo(AttestationCheck.Result.INVALID)
        // Two roots in a row: the first is not signed by the second, so the links do not hold.
        val both = AttestationCheck.googleRoots
        assertThat(AttestationCheck.check(pem(both[0].encoded) + pem(both[1].encoded), both[0].publicKey.encoded))
            .isEqualTo(AttestationCheck.Result.INVALID)
    }

    @Test
    fun a_chain_outside_its_validity_when_the_record_was_signed_is_invalid() {
        val root = AttestationCheck.googleRoots.first()
        val year = { y: Int -> Date.from(LocalDate.of(y, 1, 1).atStartOfDay(ZoneOffset.UTC).toInstant()) }

        assertThat(AttestationCheck.check(pem(root.encoded), root.publicKey.encoded, at = year(2030)))
            .isEqualTo(AttestationCheck.Result.GOOGLE_ROOT)
        // Before the root existed, and long after it ends.
        assertThat(AttestationCheck.check(pem(root.encoded), root.publicKey.encoded, at = year(2000)))
            .isEqualTo(AttestationCheck.Result.INVALID)
        assertThat(AttestationCheck.check(pem(root.encoded), root.publicKey.encoded, at = year(2100)))
            .isEqualTo(AttestationCheck.Result.INVALID)
    }

    @Test
    fun a_certificate_that_signs_another_must_be_an_authority() {
        // A self-signed certificate made with openssl with basicConstraints CA:FALSE (valid 2026-10-29 to 2126). Its own
        // signature holds, so as its own parent the link is good, and only the authority check can refuse it.
        val notCa = AttestationCheck.parse(NOT_A_CA).single()
        val chain = NOT_A_CA + NOT_A_CA
        val at = Date.from(LocalDate.of(2030, 1, 1).atStartOfDay(ZoneOffset.UTC).toInstant())

        assertThat(AttestationCheck.check(NOT_A_CA, notCa.publicKey.encoded, roots = listOf(notCa), at = at))
            .isEqualTo(AttestationCheck.Result.GOOGLE_ROOT)
        assertThat(AttestationCheck.check(chain, notCa.publicKey.encoded, roots = listOf(notCa), at = at))
            .isEqualTo(AttestationCheck.Result.INVALID)
        // A real root, which is an authority, may sign itself the same way.
        val root = AttestationCheck.googleRoots.first()
        assertThat(AttestationCheck.check(pem(root.encoded) + pem(root.encoded), root.publicKey.encoded, at = at))
            .isEqualTo(AttestationCheck.Result.GOOGLE_ROOT)
    }

    private companion object {
        const val NOT_A_CA = """-----BEGIN CERTIFICATE-----
MIIBrjCCAVSgAwIBAgIUfuzmJrAx8mfdwA+GZmCb3rdaylIwCgYIKoZIzj0EAwIw
JTEjMCEGA1UEAwwaT3BlblNjYW5uZXIgdGVzdCwgbm90IGEgQ0EwIBcNMjYxMDI5
MjAxOTQ3WhgPMjEyNjEwMDUyMDE5NDdaMCUxIzAhBgNVBAMMGk9wZW5TY2FubmVy
IHRlc3QsIG5vdCBhIENBMFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE5ROHsUjS
+MznObuebtgIUYQzZrQ8yElkKJYUnLHhcUNTSDIWDu7DpD9YJQZgV9a8O0T2X7ZN
gbzli9IGOazitqNgMF4wHQYDVR0OBBYEFNyV9LGJcrk3BQo956gsj96Nu+GZMB8G
A1UdIwQYMBaAFNyV9LGJcrk3BQo956gsj96Nu+GZMAwGA1UdEwEB/wQCMAAwDgYD
VR0PAQH/BAQDAgeAMAoGCCqGSM49BAMCA0gAMEUCIQCrnCofB+oluyCADPlEju6j
gwXZKCDLual/WSc4P2nTsAIgT2KF/xMcWg5XffJpWYEPOtW2pbCmu8wVcB2RD/2g
q6w=
-----END CERTIFICATE-----
"""
    }
}

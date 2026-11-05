// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.lan

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.security.MessageDigest
import java.security.SecureRandom

/** The per-session certificate of "Send to a computer" (A10-101): what the browser is shown, and what the phone shows next to it. */
class LanCertificateTest {
    private val now = 1_793_000_000_000L // 2026-10-26T07:33:20Z, a fixed clock

    private fun certificate(
        ips: List<ByteArray> = listOf(byteArrayOf(192.toByte(), 168.toByte(), 1, 23)),
        dns: List<String> = emptyList(),
    ) = LanCertificate.create(
        commonName = "OpenScanner 192.168.1.23",
        ipAddresses = ips,
        dnsNames = dns,
        now = now,
        random = SecureRandom(),
    )

    @Test
    fun `the certificate parses, is signed by its own key and is a version 3 leaf`() {
        val made = certificate()
        val x509 = made.certificate

        x509.verify(made.keyPair.public)
        assertThat(x509.version).isEqualTo(3)
        assertThat(x509.sigAlgName).isEqualTo("SHA256withECDSA")
        assertThat(x509.subjectX500Principal).isEqualTo(x509.issuerX500Principal)
        assertThat(x509.subjectX500Principal.name).isEqualTo("CN=OpenScanner 192.168.1.23")
        // Not a certificate authority, and good only for a TLS server's signature.
        assertThat(x509.basicConstraints).isEqualTo(-1)
        assertThat(x509.keyUsage[0]).isTrue()
        assertThat(x509.keyUsage.drop(1).none { it }).isTrue()
        assertThat(x509.extendedKeyUsage).containsExactly("1.3.6.1.5.5.7.3.1")
        assertThat(x509.criticalExtensionOIDs).containsExactly("2.5.29.19", "2.5.29.15")
        assertThat(x509.serialNumber.signum()).isEqualTo(1)
    }

    @Test
    fun `the address is in subjectAltName, which is what browsers match`() {
        val names = certificate(
            ips = listOf(byteArrayOf(192.toByte(), 168.toByte(), 1, 23), byteArrayOf(127, 0, 0, 1)),
            dns = listOf("localhost"),
        ).certificate.subjectAlternativeNames.map { it[0] as Int to it[1] as String }

        assertThat(names).containsExactly(7 to "192.168.1.23", 7 to "127.0.0.1", 2 to "localhost").inOrder()
    }

    @Test
    fun `it is valid from a day before to two days after it was made`() {
        val x509 = certificate().certificate

        assertThat(x509.notBefore.time).isEqualTo(now - LanCertificate.BACKDATE_MILLIS)
        assertThat(x509.notAfter.time).isEqualTo(now + LanCertificate.LIFETIME_MILLIS)
        x509.checkValidity(java.util.Date(now))
    }

    @Test
    fun `every certificate has its own key, serial and fingerprint`() {
        val first = certificate()
        val second = certificate()

        assertThat(second.keyPair.public.encoded).isNotEqualTo(first.keyPair.public.encoded)
        assertThat(second.certificate.serialNumber).isNotEqualTo(first.certificate.serialNumber)
        assertThat(second.fingerprint).isNotEqualTo(first.fingerprint)
    }

    @Test
    fun `the fingerprint is the SHA-256 of the DER, written as the browsers write it`() {
        val made = certificate()
        val expected = MessageDigest.getInstance("SHA-256").digest(made.certificate.encoded)

        assertThat(made.fingerprint).isEqualTo(expected)
        assertThat(LanCertificate.hexPairs(byteArrayOf(0x3F, 0x0A, 0xFF.toByte()))).isEqualTo("3F:0A:FF")
        assertThat(LanCertificate.hexPairs(made.fingerprint)).matches("([0-9A-F]{2}:){31}[0-9A-F]{2}")
    }

    @Test
    fun `DER lengths, integers, identifiers and times are encoded by the rules`() {
        assertThat(Der.tlv(Der.OCTET_STRING, ByteArray(3)).take(2)).containsExactly(0x04.toByte(), 3.toByte()).inOrder()
        assertThat(Der.tlv(Der.OCTET_STRING, ByteArray(200)).take(3))
            .containsExactly(0x04.toByte(), 0x81.toByte(), 200.toByte()).inOrder()
        assertThat(Der.tlv(Der.OCTET_STRING, ByteArray(300)).take(4))
            .containsExactly(0x04.toByte(), 0x82.toByte(), 0x01.toByte(), 0x2C.toByte()).inOrder()
        // A top bit set gets a zero in front, so the number stays positive; leading zeros go.
        assertThat(Der.integer(byteArrayOf(0x80.toByte())).toList()).containsExactly(0x02.toByte(), 2.toByte(), 0.toByte(), 0x80.toByte())
            .inOrder()
        assertThat(Der.integer(byteArrayOf(0, 0, 5)).toList()).containsExactly(0x02.toByte(), 1.toByte(), 5.toByte()).inOrder()
        // 1.2.840.10045.4.3.2, ecdsa-with-SHA256, as every certificate tool writes it.
        assertThat(Der.oid("1.2.840.10045.4.3.2").toList()).isEqualTo(
            listOf(0x06, 0x08, 0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x04, 0x03, 0x02).map { it.toByte() },
        )
        // UTCTime to 2049, GeneralizedTime from 2050.
        assertThat(Der.time(now).toString(Charsets.US_ASCII).drop(2)).isEqualTo("261026073320Z")
        val in2050 = 2_524_608_000_000L // 2050-01-01T00:00:00Z
        assertThat(Der.time(in2050)[0]).isEqualTo(Der.GENERALIZED_TIME.toByte())
        assertThat(Der.time(in2050).toString(Charsets.US_ASCII).drop(2)).isEqualTo("20500101000000Z")
    }
}

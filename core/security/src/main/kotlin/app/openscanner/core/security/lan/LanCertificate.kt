// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.security.lan

import java.io.ByteArrayOutputStream
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * The key pair and self-signed certificate one transfer session serves HTTPS with (A10-101, FR-SND-016).
 *
 * A new P-256 key is made for every session and lives only in this object, in memory: it is never written to disk or to the
 * Keystore, and it is gone when the server stops. Nothing can be pinned or reused across sessions, so a certificate that leaked
 * from one session is worth nothing in the next.
 *
 * No certificate authority can vouch for an address on a home network, so the browser warns once per session. What makes the
 * warning safe to click through is [fingerprint]: the phone shows it next to the PIN, and the browser shows the same SHA-256
 * fingerprint in its certificate viewer. When the two match, the page is the phone's and nobody is in between.
 *
 * The certificate is written here as DER by hand, with nothing but the JCA. Neither the JDK nor Android has a public certificate
 * builder, and a library (Bouncy Castle) would add megabytes for one 400-byte structure. What it carries is what browsers check
 * even on a certificate they do not trust: version 3, an ECDSA-SHA256 signature, a validity that covers the session, the address
 * in subjectAltName (Chrome ignores the common name), `CA:false`, digitalSignature and serverAuth.
 */
internal class LanCertificate private constructor(
    val keyPair: KeyPair,
    val certificate: X509Certificate,
) {
    /** SHA-256 of the certificate's DER: the 32 bytes a browser's certificate viewer shows as "SHA-256 fingerprint". */
    val fingerprint: ByteArray = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)

    companion object {
        /** How far back the certificate is valid from, so a computer whose clock is a little behind does not call it "not yet valid". */
        const val BACKDATE_MILLIS: Long = 24L * 60 * 60 * 1000

        /** How long it is valid for after it is made. A session ends within the hour; this leaves room for a fast clock. */
        const val LIFETIME_MILLIS: Long = 2L * 24 * 60 * 60 * 1000

        private const val SERIAL_BYTES = 16
        private const val CURVE = "secp256r1"
        private const val SIGNATURE = "SHA256withECDSA"

        /**
         * A fresh key and a certificate for [ipAddresses] (four bytes each) and [dnsNames], valid from a day before [now] to two days
         * after it.
         */
        fun create(
            commonName: String,
            ipAddresses: List<ByteArray>,
            dnsNames: List<String>,
            now: Long,
            random: SecureRandom,
        ): LanCertificate {
            require(ipAddresses.isNotEmpty() || dnsNames.isNotEmpty()) { "A certificate names at least one address" }
            val generator = KeyPairGenerator.getInstance("EC")
            generator.initialize(ECGenParameterSpec(CURVE), random)
            val keyPair = generator.generateKeyPair()

            val serial = ByteArray(SERIAL_BYTES).also(random::nextBytes)
            // A positive serial with no leading zero byte: the top bit is cleared and the next one set.
            serial[0] = ((serial[0].toInt() and 0x7F) or 0x40).toByte()
            val name = Der.name(commonName)
            val algorithm = Der.sequence(Der.oid(OID_ECDSA_SHA256))
            val tbs = Der.sequence(
                Der.explicit(0, Der.integer(byteArrayOf(2))),
                Der.integer(serial),
                algorithm,
                name,
                Der.sequence(Der.time(now - BACKDATE_MILLIS), Der.time(now + LIFETIME_MILLIS)),
                name,
                // The JCA's encoding of a public key is already a SubjectPublicKeyInfo.
                keyPair.public.encoded,
                Der.explicit(3, Der.sequence(*extensions(ipAddresses, dnsNames))),
            )
            val signer = Signature.getInstance(SIGNATURE)
            signer.initSign(keyPair.private, random)
            signer.update(tbs)
            val der = Der.sequence(tbs, algorithm, Der.bitString(signer.sign()))
            val certificate = CertificateFactory.getInstance("X.509").generateCertificate(der.inputStream()) as X509Certificate
            return LanCertificate(keyPair, certificate)
        }

        /** [bytes] as the browsers show a fingerprint: upper-case hex pairs joined by [separator]. */
        fun hexPairs(bytes: ByteArray, separator: String = ":"): String =
            bytes.joinToString(separator) { String.format(Locale.ROOT, "%02X", it.toInt() and 0xFF) }

        private fun extensions(ipAddresses: List<ByteArray>, dnsNames: List<String>): Array<ByteArray> {
            val altNames = ipAddresses.map { ip ->
                require(ip.size == LanAddress.IPV4_BYTES) { "Not an IPv4 address" }
                Der.tlv(TAG_SAN_IP, ip)
            } + dnsNames.map { Der.tlv(TAG_SAN_DNS, it.toByteArray(Charsets.US_ASCII)) }
            return arrayOf(
                Der.extension(OID_BASIC_CONSTRAINTS, critical = true, value = Der.sequence()),
                // keyUsage: digitalSignature alone (bit 0), as a BIT STRING with seven unused bits.
                Der.extension(OID_KEY_USAGE, critical = true, value = Der.tlv(Der.BIT_STRING, byteArrayOf(7, 0x80.toByte()))),
                Der.extension(OID_EXT_KEY_USAGE, critical = false, value = Der.sequence(Der.oid(OID_SERVER_AUTH))),
                Der.extension(OID_SUBJECT_ALT_NAME, critical = false, value = Der.sequence(*altNames.toTypedArray())),
            )
        }

        private const val OID_ECDSA_SHA256 = "1.2.840.10045.4.3.2"
        private const val OID_BASIC_CONSTRAINTS = "2.5.29.19"
        private const val OID_KEY_USAGE = "2.5.29.15"
        private const val OID_EXT_KEY_USAGE = "2.5.29.37"
        private const val OID_SUBJECT_ALT_NAME = "2.5.29.17"
        private const val OID_SERVER_AUTH = "1.3.6.1.5.5.7.3.1"

        /** GeneralName's dNSName [2] and iPAddress [7], both implicit and primitive. */
        private const val TAG_SAN_DNS = 0x82
        private const val TAG_SAN_IP = 0x87
    }
}

/** The few DER encodings a certificate needs (X.690). Each function returns one complete tag-length-value. */
internal object Der {
    const val BOOLEAN = 0x01
    const val INTEGER = 0x02
    const val BIT_STRING = 0x03
    const val OCTET_STRING = 0x04
    const val OBJECT_ID = 0x06
    const val UTF8_STRING = 0x0C
    const val UTC_TIME = 0x17
    const val GENERALIZED_TIME = 0x18
    const val SEQUENCE = 0x30
    const val SET = 0x31
    private const val CONTEXT_CONSTRUCTED = 0xA0
    private const val OID_COMMON_NAME = "2.5.4.3"

    /** UTCTime holds two-digit years up to 2049; from 2050 RFC 5280 asks for GeneralizedTime. */
    private const val LAST_UTC_YEAR = 2049
    private const val SHORT_LENGTH_LIMIT = 0x80
    private const val BASE_128 = 0x80

    fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(content.size + 6)
        out.write(tag)
        writeLength(out, content.size)
        out.write(content)
        return out.toByteArray()
    }

    fun sequence(vararg parts: ByteArray): ByteArray = tlv(SEQUENCE, concat(parts))

    fun set(vararg parts: ByteArray): ByteArray = tlv(SET, concat(parts))

    /** [content] wrapped in the explicit context tag [n]: `[0]` is the version, `[3]` the extensions. */
    fun explicit(n: Int, content: ByteArray): ByteArray = tlv(CONTEXT_CONSTRUCTED or n, content)

    /** A non-negative INTEGER from big-endian [magnitude], with the zero byte that keeps its top bit from reading as a sign. */
    fun integer(magnitude: ByteArray): ByteArray {
        val significant = magnitude.dropWhile { it == 0.toByte() }.toByteArray()
        val trimmed = if (significant.isEmpty()) byteArrayOf(0) else significant
        val body = if (trimmed[0].toInt() and 0x80 != 0) byteArrayOf(0) + trimmed else trimmed
        return tlv(INTEGER, body)
    }

    fun bitString(bytes: ByteArray): ByteArray = tlv(BIT_STRING, byteArrayOf(0) + bytes)

    fun octetString(bytes: ByteArray): ByteArray = tlv(OCTET_STRING, bytes)

    fun oid(dotted: String): ByteArray {
        val arcs = dotted.split('.').map { it.toLong() }
        require(arcs.size >= 2) { "An object identifier has at least two arcs" }
        val out = ByteArrayOutputStream()
        writeBase128(out, arcs[0] * 40 + arcs[1])
        arcs.drop(2).forEach { writeBase128(out, it) }
        return tlv(OBJECT_ID, out.toByteArray())
    }

    /** A Name with a single common name: `SEQUENCE { SET { SEQUENCE { CN, UTF8String } } }`. */
    fun name(commonName: String): ByteArray =
        sequence(set(sequence(oid(OID_COMMON_NAME), tlv(UTF8_STRING, commonName.toByteArray(Charsets.UTF_8)))))

    /** An X.509 Extension: `SEQUENCE { extnID, critical (only when true), extnValue OCTET STRING }`. */
    fun extension(id: String, critical: Boolean, value: ByteArray): ByteArray =
        if (critical) {
            sequence(oid(id), tlv(BOOLEAN, byteArrayOf(0xFF.toByte())), octetString(value))
        } else {
            sequence(oid(id), octetString(value))
        }

    /** [millis] as UTCTime (to 2049) or GeneralizedTime (from 2050), in UTC to the second. */
    fun time(millis: Long): ByteArray {
        val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = millis }
        val year = calendar.get(Calendar.YEAR)
        // Locale.ROOT: a locale with its own digits must not reach a field that only ASCII digits may fill.
        val rest = String.format(
            Locale.ROOT,
            "%02d%02d%02d%02d%02dZ",
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH),
            calendar.get(Calendar.HOUR_OF_DAY),
            calendar.get(Calendar.MINUTE),
            calendar.get(Calendar.SECOND),
        )
        return if (year <= LAST_UTC_YEAR) {
            tlv(UTC_TIME, (String.format(Locale.ROOT, "%02d", year % 100) + rest).toByteArray(Charsets.US_ASCII))
        } else {
            tlv(GENERALIZED_TIME, (String.format(Locale.ROOT, "%04d", year) + rest).toByteArray(Charsets.US_ASCII))
        }
    }

    private fun concat(parts: Array<out ByteArray>): ByteArray {
        val out = ByteArrayOutputStream(parts.sumOf { it.size })
        parts.forEach { out.write(it) }
        return out.toByteArray()
    }

    private fun writeLength(out: ByteArrayOutputStream, length: Int) {
        if (length < SHORT_LENGTH_LIMIT) {
            out.write(length)
            return
        }
        var bytes = 0
        var rest = length
        while (rest > 0) {
            bytes++
            rest = rest ushr 8
        }
        out.write(SHORT_LENGTH_LIMIT or bytes)
        for (shift in (bytes - 1) downTo 0) out.write((length ushr (shift * 8)) and 0xFF)
    }

    private fun writeBase128(out: ByteArrayOutputStream, value: Long) {
        val groups = ArrayDeque<Int>()
        var rest = value
        do {
            groups.addFirst((rest and 0x7F).toInt())
            rest = rest ushr 7
        } while (rest > 0)
        while (groups.size > 1) out.write(groups.removeFirst() or BASE_128)
        out.write(groups.removeFirst())
    }
}

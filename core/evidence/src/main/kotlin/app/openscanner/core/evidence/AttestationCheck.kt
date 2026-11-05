// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.evidence

import java.io.ByteArrayInputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Date

/**
 * Whether the evidence key's attestation chain says it lives in secure hardware (M1 1.23-01): every certificate is signed by the
 * next, the last is one of Google's hardware attestation roots, and the first is the key that signed the record. Google publishes
 * the roots (`android.googleapis.com/attestation/root`); the two current ones ship with the app, so the check needs no network.
 *
 * Each certificate must also have been valid when the record was signed, and each one that signs another must be a
 * certificate authority allowed to (A1b-017): basic constraints CA, a path length that admits the certificates below it, and,
 * when a key usage is given, the certificate-signing bit. These are the checks a PKIX path validation makes, which is how
 * Google's own attestation verifier checks a chain; without them an expired intermediate, or a leaf that signed another
 * certificate, still read as vouched for.
 *
 * What it does not do: read the attestation extension's security level field, or check Google's revocation list, which is
 * online. A chain that reaches a Google root came from a device whose keystore Google certified; that is what it says.
 */
object AttestationCheck {
    enum class Result {
        /** The chain is whole and ends at a Google hardware attestation root. */
        GOOGLE_ROOT,

        /** The chain is whole but ends somewhere else: a software keystore (an emulator) or an unknown maker. */
        OTHER_ROOT,

        /** No chain was kept with the record. */
        NONE,

        /** The chain is broken, or its first certificate is not the signing key. */
        INVALID,
    }

    /**
     * @param at when the record was signed: every certificate of the chain must have been valid then. Now when unknown.
     */
    fun check(
        chainPem: String,
        signingKey: ByteArray,
        roots: List<X509Certificate> = googleRoots,
        at: Date = Date(),
    ): Result {
        if (chainPem.isBlank()) return Result.NONE
        val chain = runCatching { parse(chainPem) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return Result.INVALID
        if (!chain.first().publicKey.encoded.contentEquals(signingKey)) return Result.INVALID
        val linked = chain.zipWithNext().all { (child, parent) ->
            runCatching { child.verify(parent.publicKey) }.isSuccess
        }
        if (!linked) return Result.INVALID
        if (chain.any { !validAt(it, at) }) return Result.INVALID
        // Every certificate that signs another must be allowed to: the one at [index] has index - 1 authorities below it.
        val authorities = chain.withIndex().drop(1).all { (index, certificate) -> mayIssue(certificate, index - 1) }
        if (!authorities) return Result.INVALID
        val top = chain.last()
        val atRoot = roots.any { root ->
            root.publicKey.encoded.contentEquals(top.publicKey.encoded) ||
                runCatching { top.verify(root.publicKey) }.isSuccess
        }
        return if (atRoot) Result.GOOGLE_ROOT else Result.OTHER_ROOT
    }

    /** True when [certificate] was within its validity period at [at]. */
    private fun validAt(certificate: X509Certificate, at: Date): Boolean =
        runCatching { certificate.checkValidity(at) }.isSuccess

    /**
     * True when [certificate] is a certificate authority that may sign a chain with [authoritiesBelow] more authorities under
     * it: basic constraints CA (getBasicConstraints is -1 for a certificate that is not one, else the path length allowed,
     * Int.MAX_VALUE for none), and the key-certificate-signing bit when the certificate limits its key's use.
     */
    private fun mayIssue(certificate: X509Certificate, authoritiesBelow: Int): Boolean {
        val pathLength = certificate.basicConstraints
        if (pathLength < 0 || pathLength < authoritiesBelow) return false
        val usage = certificate.keyUsage ?: return true
        return usage.size > KEY_CERT_SIGN && usage[KEY_CERT_SIGN]
    }

    fun parse(pem: String): List<X509Certificate> =
        CertificateFactory.getInstance("X.509")
            .generateCertificates(ByteArrayInputStream(pem.toByteArray(Charsets.US_ASCII)))
            .map { it as X509Certificate }

    /** The roots shipped with the app, read once. */
    val googleRoots: List<X509Certificate> by lazy {
        val pem = AttestationCheck::class.java.getResourceAsStream(ROOTS)
            ?.use { it.readBytes().decodeToString() }
            .orEmpty()
        runCatching { parse(pem) }.getOrDefault(emptyList())
    }

    private const val ROOTS = "/app/openscanner/core/evidence/google-attestation-roots.pem"

    /** keyCertSign in the KeyUsage bit string (RFC 5280 4.2.1.3). */
    private const val KEY_CERT_SIGN = 5
}

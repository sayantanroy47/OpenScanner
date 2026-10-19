// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.evidence

import java.io.ByteArrayInputStream
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/**
 * Whether the evidence key's attestation chain says it lives in secure hardware (M1 1.23-01): every certificate is signed by the
 * next, the last is one of Google's hardware attestation roots, and the first is the key that signed the record. Google publishes
 * the roots (`android.googleapis.com/attestation/root`); the two current ones ship with the app, so the check needs no network.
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

    fun check(chainPem: String, signingKey: ByteArray, roots: List<X509Certificate> = googleRoots): Result {
        if (chainPem.isBlank()) return Result.NONE
        val chain = runCatching { parse(chainPem) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return Result.INVALID
        if (!chain.first().publicKey.encoded.contentEquals(signingKey)) return Result.INVALID
        val linked = chain.zipWithNext().all { (child, parent) ->
            runCatching { child.verify(parent.publicKey) }.isSuccess
        }
        if (!linked) return Result.INVALID
        val top = chain.last()
        val atRoot = roots.any { root ->
            root.publicKey.encoded.contentEquals(top.publicKey.encoded) ||
                runCatching { top.verify(root.publicKey) }.isSuccess
        }
        return if (atRoot) Result.GOOGLE_ROOT else Result.OTHER_ROOT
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
}

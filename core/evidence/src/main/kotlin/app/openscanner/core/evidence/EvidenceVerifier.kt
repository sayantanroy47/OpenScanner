// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.evidence

import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** The files of an evidence record: the manifest as signed, the signature, the key, the attestation chain (M1 1.23-02). */
class EvidenceBundle(
    /** The manifest's bytes exactly as they were signed. */
    val manifest: ByteArray,
    /** The ASN.1 DER signature over [manifest]. */
    val signature: ByteArray,
    /** The signing key, X.509 SubjectPublicKeyInfo DER. */
    val publicKey: ByteArray,
    /** The key's attestation chain as PEM, leaf first; empty when the key has none. */
    val attestationPem: String = "",
    /** The counter-signature over [manifest] by a key that needs the screen lock, or null when none was made (1.23-04). */
    val counterSignature: ByteArray? = null,
    /** That key, X.509 SubjectPublicKeyInfo DER. */
    val counterKey: ByteArray? = null,
) {
    /** The files of the record by their path in an export: signature and key in Base64, the rest as they are. */
    fun files(): Map<String, ByteArray> = linkedMapOf(
        MANIFEST to manifest,
        SIGNATURE to Base64.getEncoder().encode(signature),
        PUBLIC_KEY to Base64.getEncoder().encode(publicKey),
        ATTESTATION to attestationPem.toByteArray(Charsets.UTF_8),
    ).apply {
        if (counterSignature != null && counterKey != null) {
            put(COUNTER_SIGNATURE, Base64.getEncoder().encode(counterSignature))
            put(COUNTER_KEY, Base64.getEncoder().encode(counterKey))
        }
    }

    /** This record with a counter-signature added. */
    fun countersigned(signature: ByteArray, key: ByteArray): EvidenceBundle =
        EvidenceBundle(manifest, this.signature, publicKey, attestationPem, signature, key)

    companion object {
        const val MANIFEST = "evidence/manifest.json"
        const val SIGNATURE = "evidence/manifest.sig"
        const val PUBLIC_KEY = "evidence/manifest.pub"
        const val ATTESTATION = "evidence/attestation.pem"
        const val COUNTER_SIGNATURE = "evidence/countersign.sig"
        const val COUNTER_KEY = "evidence/countersign.pub"

        /** The files of a record, by their path in an export. */
        val NAMES: List<String> = listOf(MANIFEST, SIGNATURE, PUBLIC_KEY, ATTESTATION, COUNTER_SIGNATURE, COUNTER_KEY)

        /** The record in [files], or null when the manifest, the signature or the key is missing or not Base64. */
        fun from(files: Map<String, ByteArray>): EvidenceBundle? = runCatching {
            EvidenceBundle(
                manifest = files.getValue(MANIFEST),
                signature = Base64.getMimeDecoder().decode(files.getValue(SIGNATURE)),
                publicKey = Base64.getMimeDecoder().decode(files.getValue(PUBLIC_KEY)),
                attestationPem = files[ATTESTATION]?.toString(Charsets.UTF_8).orEmpty(),
                counterSignature = files[COUNTER_SIGNATURE]?.let { Base64.getMimeDecoder().decode(it) },
                counterKey = files[COUNTER_KEY]?.let { Base64.getMimeDecoder().decode(it) },
            )
        }.getOrNull()
    }
}

/** Making a bundle from a manifest and a signer. */
object EvidenceSealer {
    fun seal(manifest: EvidenceManifest, signer: EvidenceSigner): EvidenceBundle {
        val bytes = EvidenceManifests.bytes(manifest)
        return EvidenceBundle(
            manifest = bytes,
            signature = signer.sign(bytes),
            publicKey = signer.publicKeyDer(),
            attestationPem = signer.attestationChainPem(),
        )
    }
}

/** What a page file is for the check: the hash of its bytes and how many there are. Taken streaming, so a page is never held whole. */
class PageDigest(val sha256: String, val bytes: Long) {
    companion object {
        fun of(bytes: ByteArray): PageDigest = PageDigest(EvidenceManifests.sha256Hex(bytes), bytes.size.toLong())

        fun of(file: java.io.File): PageDigest = PageDigest(EvidenceManifests.sha256Hex(file), file.length())

        fun of(input: java.io.InputStream): PageDigest {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(BUFFER)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
                total += read
            }
            return PageDigest(EvidenceManifests.hex(digest.digest()), total)
        }

        private const val BUFFER = 64 * 1024
    }
}

/** What checking an evidence record found (M1 1.23-04). */
sealed interface EvidenceProblem {
    /** The manifest is not one this build can read (damaged, or not an evidence manifest). */
    data object ManifestUnreadable : EvidenceProblem

    /** The manifest is of a version this build does not know. */
    data class UnsupportedVersion(val version: Int) : EvidenceProblem

    /** The signature does not match the manifest and the key: the manifest was changed, or signed by another key. */
    data object SignatureInvalid : EvidenceProblem

    /** The key is not the one this phone's evidence key is (when the checker knows which that is). */
    data object UnexpectedKey : EvidenceProblem

    /** A page the manifest lists is not there. */
    data class PageMissing(val file: String) : EvidenceProblem

    /** A page is there, and its bytes are not the ones that were signed. */
    data class PageChanged(val file: String) : EvidenceProblem

    /** A page file is there that the manifest does not list: something was added. */
    data class PageExtra(val file: String) : EvidenceProblem

    /** A counter-signature is there and does not match the manifest and its key (1.23-04). */
    data object CounterSignatureInvalid : EvidenceProblem
}

class EvidenceVerdict(
    val problems: List<EvidenceProblem>,
    val manifest: EvidenceManifest?,
    /** SHA-256 of the signing key, lower-case hex: what to compare with a key known from somewhere else. */
    val keyFingerprint: String?,
    /** True when a counter-signature is there and holds: the person who unlocked the phone approved the record. */
    val countersigned: Boolean = false,
    /** What the key's attestation chain says about where the key lives (1.23-01). */
    val attestation: AttestationCheck.Result = AttestationCheck.Result.NONE,
) {
    val valid: Boolean get() = problems.isEmpty()
}

/**
 * Checking an evidence record (M1 1.23-04): the signature over the manifest, and every page against the hash in it.
 *
 * It uses nothing the app owns - the JDK's own ECDSA and SHA-256 - so a third party can do exactly what this does with
 * `openssl` and `sha256sum` (`docs/evidence-format.md`), which is the point of the format.
 */
object EvidenceVerifier {
    /**
     * @param pages the page files that are there, by their path in the record, as their digests.
     * @param expectedKeyFingerprint when set, the key must be this one (this phone's own key, for "signed by me").
     */
    fun verify(
        bundle: EvidenceBundle,
        pages: Map<String, PageDigest>,
        expectedKeyFingerprint: String? = null,
    ): EvidenceVerdict {
        val problems = ArrayList<EvidenceProblem>()
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(bundle.publicKey).let(EvidenceManifests::hex)
        val manifest = EvidenceManifests.read(bundle.manifest)
        if (manifest == null || manifest.format != EvidenceManifest.FORMAT) {
            return EvidenceVerdict(listOf(EvidenceProblem.ManifestUnreadable), null, fingerprint)
        }
        if (manifest.version != EvidenceManifest.VERSION) {
            return EvidenceVerdict(listOf(EvidenceProblem.UnsupportedVersion(manifest.version)), manifest, fingerprint)
        }
        if (!signatureHolds(bundle)) problems += EvidenceProblem.SignatureInvalid
        if (expectedKeyFingerprint != null && !fingerprint.equals(expectedKeyFingerprint, ignoreCase = true)) {
            problems += EvidenceProblem.UnexpectedKey
        }
        val listed = manifest.pages.map { it.file }.toSet()
        for (page in manifest.pages) {
            val found = pages[page.file]
            when {
                found == null -> {
                    problems += EvidenceProblem.PageMissing(page.file)
                }

                found.sha256 != page.sha256 || found.bytes != page.bytes -> {
                    problems += EvidenceProblem.PageChanged(page.file)
                }
            }
        }
        for (file in pages.keys.filter { it !in listed }.sorted()) problems += EvidenceProblem.PageExtra(file)
        val counter = bundle.counterSignature
        val counterKey = bundle.counterKey
        val countersigned = counter != null && counterKey != null && holds(bundle.manifest, counter, counterKey)
        if ((counter != null || counterKey != null) && !countersigned) {
            problems += EvidenceProblem.CounterSignatureInvalid
        }
        // Each certificate is judged as at the moment the record was signed (A1b-017): a chain that has expired since does not
        // undo a record made while it was good, and one not yet valid then does not vouch for it.
        val signedAt = runCatching { java.util.Date.from(java.time.Instant.parse(manifest.createdAt)) }.getOrNull()
        val attestation = AttestationCheck.check(bundle.attestationPem, bundle.publicKey, at = signedAt ?: java.util.Date())
        return EvidenceVerdict(problems, manifest, fingerprint, countersigned, attestation)
    }

    private fun signatureHolds(bundle: EvidenceBundle): Boolean =
        holds(bundle.manifest, bundle.signature, bundle.publicKey)

    private fun holds(data: ByteArray, signature: ByteArray, publicKey: ByteArray): Boolean = runCatching {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKey))
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(data)
            verify(signature)
        }
    }.getOrDefault(false)
}

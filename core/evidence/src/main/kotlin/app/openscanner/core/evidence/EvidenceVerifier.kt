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
) {
    /** The files of the record by their path in an export: signature and key in Base64, the rest as they are. */
    fun files(): Map<String, ByteArray> = linkedMapOf(
        MANIFEST to manifest,
        SIGNATURE to Base64.getEncoder().encode(signature),
        PUBLIC_KEY to Base64.getEncoder().encode(publicKey),
        ATTESTATION to attestationPem.toByteArray(Charsets.UTF_8),
    )

    companion object {
        const val MANIFEST = "evidence/manifest.json"
        const val SIGNATURE = "evidence/manifest.sig"
        const val PUBLIC_KEY = "evidence/manifest.pub"
        const val ATTESTATION = "evidence/attestation.pem"

        /** The files of a record, by their path in an export. */
        val NAMES: List<String> = listOf(MANIFEST, SIGNATURE, PUBLIC_KEY, ATTESTATION)

        /** The record in [files], or null when the manifest, the signature or the key is missing or not Base64. */
        fun from(files: Map<String, ByteArray>): EvidenceBundle? = runCatching {
            EvidenceBundle(
                manifest = files.getValue(MANIFEST),
                signature = Base64.getMimeDecoder().decode(files.getValue(SIGNATURE)),
                publicKey = Base64.getMimeDecoder().decode(files.getValue(PUBLIC_KEY)),
                attestationPem = files[ATTESTATION]?.toString(Charsets.UTF_8).orEmpty(),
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
}

class EvidenceVerdict(
    val problems: List<EvidenceProblem>,
    val manifest: EvidenceManifest?,
    /** SHA-256 of the signing key, lower-case hex: what to compare with a key known from somewhere else. */
    val keyFingerprint: String?,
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
        return EvidenceVerdict(problems, manifest, fingerprint)
    }

    private fun signatureHolds(bundle: EvidenceBundle): Boolean = runCatching {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bundle.publicKey))
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(bundle.manifest)
            verify(bundle.signature)
        }
    }.getOrDefault(false)
}

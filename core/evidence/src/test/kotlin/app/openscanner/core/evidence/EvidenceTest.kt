// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.evidence

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * Sealing and verifying evidence (M1 1.23-02, 1.23-04): a record verifies, and changing anything - a page, the manifest, the
 * signature, the key - makes it fail, and says which part.
 */
class EvidenceTest {
    @get:Rule
    val temp = TemporaryFolder()

    /** A signer with a software key, standing in for the phone's; the arithmetic is the same ECDSA P-256 / SHA-256. */
    private class SoftwareSigner : EvidenceSigner {
        private val pair = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()

        override fun sign(data: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
            initSign(pair.private)
            update(data)
            sign()
        }

        override fun publicKeyDer(): ByteArray = pair.public.encoded

        override fun attestationChainPem(): String = ""
    }

    private val signer = SoftwareSigner()
    private val app = EvidenceManifest.AppInfo("OpenScanner", "1.0.0", 10000)
    private val device = EvidenceManifest.DeviceInfo("Acme", "Phone-1", 36)

    private fun page(index: Int, bytes: ByteArray, timeFromFile: Boolean = false) = EvidencePageInput(
        index = index,
        original = temp.newFile("p$index.jpg").also { it.writeBytes(bytes) },
        recipeSha256 = EvidenceManifests.sha256Hex("recipe$index".toByteArray()),
        capturedAt = "2026-10-09T09:41:0${index}Z",
        timeFromFile = timeFromFile,
    )

    private val originals = listOf(ByteArray(2000) { (it * 7).toByte() }, ByteArray(3500) { (it * 13).toByte() })

    private fun sealed(location: EvidenceManifest.LocationInfo? = null): EvidenceBundle {
        val manifest = EvidenceManifests.build(
            documentId = "doc-1",
            createdAt = "2026-10-09T09:41:07Z",
            app = app,
            device = device,
            location = location,
            stamp = true,
            pages = originals.mapIndexed { i, bytes -> page(i, bytes) },
        )
        return EvidenceSealer.seal(manifest, signer)
    }

    private fun pagesOf(vararg bytes: ByteArray): Map<String, PageDigest> =
        bytes.mapIndexed { i, b -> EvidenceManifest.pageFile(i) to PageDigest.of(b) }.toMap()

    @Test
    fun a_position_that_is_not_a_number_is_left_out_so_the_record_still_reads_back() {
        val bundle = sealed(EvidenceManifest.LocationInfo(Double.NaN, -0.1246, 12f, "2026-10-09T09:41:05Z"))

        val manifest = EvidenceManifests.read(bundle.manifest)

        assertThat(manifest).isNotNull()
        assertThat(manifest!!.location).isNull()
        assertThat(EvidenceVerifier.verify(bundle, pagesOf(originals[0], originals[1])).valid).isTrue()
    }

    @Test
    fun an_untouched_record_verifies_and_says_who_signed_it() {
        val bundle = sealed(EvidenceManifest.LocationInfo(51.5007, -0.1246, 12f, "2026-10-09T09:41:05Z"))

        val verdict = EvidenceVerifier.verify(bundle, pagesOf(originals[0], originals[1]))

        assertThat(verdict.problems).isEmpty()
        assertThat(verdict.valid).isTrue()
        assertThat(verdict.manifest!!.pages).hasSize(2)
        assertThat(verdict.manifest!!.location!!.latitude).isEqualTo(51.5007)
        assertThat(verdict.keyFingerprint).hasLength(64)
        assertThat(
            EvidenceVerifier.verify(
                bundle,
                pagesOf(originals[0], originals[1]),
                expectedKeyFingerprint = verdict.keyFingerprint,
            )
                .valid,
        ).isTrue()
    }

    @Test
    fun a_counter_signature_survives_the_export_files_and_verifies() {
        val counter = SoftwareSigner()
        val bundle = sealed().let { it.countersigned(counter.sign(it.manifest), counter.publicKeyDer()) }

        val reread = EvidenceBundle.from(bundle.files())!!
        val verdict = EvidenceVerifier.verify(reread, pagesOf(originals[0], originals[1]))

        assertThat(bundle.files().keys).containsAtLeast(EvidenceBundle.COUNTER_SIGNATURE, EvidenceBundle.COUNTER_KEY)
        assertThat(verdict.valid).isTrue()
        assertThat(verdict.countersigned).isTrue()
    }

    @Test
    fun a_counter_signature_by_another_key_or_over_other_bytes_is_a_problem_and_none_is_not() {
        val counter = SoftwareSigner()
        val plain = sealed()
        val wrong = plain.countersigned(counter.sign("something else".toByteArray()), counter.publicKeyDer())

        val verdict = EvidenceVerifier.verify(wrong, pagesOf(originals[0], originals[1]))

        assertThat(verdict.problems).containsExactly(EvidenceProblem.CounterSignatureInvalid)
        assertThat(verdict.countersigned).isFalse()
        assertThat(EvidenceVerifier.verify(plain, pagesOf(originals[0], originals[1])).countersigned).isFalse()
        assertThat(EvidenceVerifier.verify(plain, pagesOf(originals[0], originals[1])).valid).isTrue()
    }

    @Test
    fun the_manifest_is_the_shape_the_specification_gives_with_the_keys_in_its_order() {
        val text = String(sealed().manifest, Charsets.UTF_8)

        assertThat(text).startsWith(
            "{\"format\":\"openscanner-evidence\",\"version\":1,\"documentId\":\"doc-1\"," +
                "\"createdAt\":\"2026-10-09T09:41:07Z\"," +
                "\"app\":{\"name\":\"OpenScanner\",\"version\":\"1.0.0\",\"versionCode\":10000}," +
                "\"device\":{\"manufacturer\":\"Acme\",\"model\":\"Phone-1\",\"sdk\":36}," +
                "\"location\":null,\"stamp\":true,\"pages\":[{",
        )
        assertThat(text).doesNotContain(" ")
        assertThat(text).doesNotContain("\n")
        // And it reads back as what was written.
        assertThat(EvidenceManifests.read(text.toByteArray())!!.pages.map { it.file })
            .containsExactly("pages/page-001.jpg", "pages/page-002.jpg").inOrder()
    }

    @Test
    fun a_page_whose_time_came_from_its_file_is_marked_and_a_page_with_a_kept_time_is_not() {
        val kept = page(0, originals[0])
        val fromFile = page(1, originals[1], timeFromFile = true)
        val manifest = EvidenceManifests.build(
            documentId = "doc-1",
            createdAt = "2026-10-09T09:41:07Z",
            app = app,
            device = device,
            location = null,
            stamp = false,
            pages = listOf(kept, fromFile),
        )
        val text = String(EvidenceManifests.bytes(manifest), Charsets.UTF_8)

        // Only the page whose time came from the file carries the mark, so a record with every time kept is the same bytes as before.
        assertThat(text.split("\"timeFromFile\":true")).hasSize(2)
        assertThat(EvidenceManifests.read(text.toByteArray())!!.pages.map { it.timeFromFile }).containsExactly(false, true).inOrder()
    }

    @Test
    fun a_page_that_was_changed_by_a_single_byte_fails_and_names_the_page() {
        val bundle = sealed()
        val tampered = originals[1].copyOf().also { it[100] = (it[100] + 1).toByte() }

        val verdict = EvidenceVerifier.verify(bundle, pagesOf(originals[0], tampered))

        assertThat(verdict.valid).isFalse()
        assertThat(verdict.problems).containsExactly(EvidenceProblem.PageChanged("pages/page-002.jpg"))
    }

    @Test
    fun a_page_missing_or_added_fails() {
        val bundle = sealed()

        val missing = EvidenceVerifier.verify(bundle, pagesOf(originals[0]))
        assertThat(missing.problems).containsExactly(EvidenceProblem.PageMissing("pages/page-002.jpg"))

        val added = pagesOf(originals[0], originals[1]) + ("pages/page-003.jpg" to PageDigest.of(ByteArray(4)))
        val extra = EvidenceVerifier.verify(bundle, added)
        assertThat(extra.problems).containsExactly(EvidenceProblem.PageExtra("pages/page-003.jpg"))
    }

    @Test
    fun a_manifest_changed_after_signing_fails_the_signature() {
        val bundle = sealed()
        val text = String(bundle.manifest, Charsets.UTF_8).replace("Phone-1", "Phone 2")
        val forged = EvidenceBundle(
            text.toByteArray(Charsets.UTF_8),
            bundle.signature,
            bundle.publicKey,
            bundle.attestationPem,
        )

        val verdict = EvidenceVerifier.verify(forged, pagesOf(originals[0], originals[1]))

        assertThat(verdict.problems).containsExactly(EvidenceProblem.SignatureInvalid)
    }

    @Test
    fun a_manifest_signed_again_by_someone_else_has_a_valid_signature_but_not_the_expected_key() {
        val original = sealed()
        val other = SoftwareSigner()
        val resigned = EvidenceSealer.seal(EvidenceManifests.read(original.manifest)!!, other)
        val mine = EvidenceVerifier.verify(original, pagesOf(originals[0], originals[1])).keyFingerprint

        val pages = pagesOf(originals[0], originals[1])
        val verdict = EvidenceVerifier.verify(resigned, pages, expectedKeyFingerprint = mine)

        assertThat(verdict.problems).containsExactly(EvidenceProblem.UnexpectedKey)
    }

    @Test
    fun a_damaged_signature_a_swapped_key_and_a_damaged_manifest_each_fail() {
        val bundle = sealed()
        val pages = pagesOf(originals[0], originals[1])

        val badSignature = EvidenceBundle(bundle.manifest, ByteArray(70) { 1 }, bundle.publicKey)
        assertThat(EvidenceVerifier.verify(badSignature, pages).problems)
            .containsExactly(EvidenceProblem.SignatureInvalid)

        val swapped = EvidenceBundle(bundle.manifest, bundle.signature, SoftwareSigner().publicKeyDer())
        assertThat(EvidenceVerifier.verify(swapped, pages).problems).containsExactly(EvidenceProblem.SignatureInvalid)

        val garbage = EvidenceBundle("not json".toByteArray(), bundle.signature, bundle.publicKey)
        assertThat(EvidenceVerifier.verify(garbage, pages).problems).containsExactly(EvidenceProblem.ManifestUnreadable)
    }

    @Test
    fun a_manifest_of_a_version_this_build_does_not_know_is_refused_and_says_which() {
        val bundle = sealed()
        val text = String(bundle.manifest, Charsets.UTF_8).replace("\"version\":1,", "\"version\":7,")
        val newer = EvidenceBundle(text.toByteArray(), bundle.signature, bundle.publicKey)

        val verdict = EvidenceVerifier.verify(newer, pagesOf(originals[0], originals[1]))

        assertThat(verdict.problems).containsExactly(EvidenceProblem.UnsupportedVersion(7))
    }

    @Test
    fun the_files_of_a_record_read_back_into_the_same_record() {
        val bundle = sealed()

        val again = EvidenceBundle.from(bundle.files())!!

        assertThat(again.manifest).isEqualTo(bundle.manifest)
        assertThat(again.signature).isEqualTo(bundle.signature)
        assertThat(again.publicKey).isEqualTo(bundle.publicKey)
        assertThat(EvidenceVerifier.verify(again, pagesOf(originals[0], originals[1])).valid).isTrue()
        assertThat(EvidenceBundle.from(bundle.files() - EvidenceBundle.SIGNATURE)).isNull()
    }

    @Test
    fun strings_are_escaped_so_the_manifest_is_always_valid_json() {
        val manifest = EvidenceManifest(
            documentId = "a\"b\\c\nd",
            createdAt = "2026-10-09T09:41:07Z",
            app = EvidenceManifest.AppInfo("Open\tScanner", "1.0", 1),
            device = EvidenceManifest.DeviceInfo("Ac\u0001me", "é€漢", 36),
            location = null,
            stamp = false,
            pages = emptyList(),
        )

        val read = EvidenceManifests.read(EvidenceManifests.bytes(manifest))

        assertThat(read).isEqualTo(manifest)
    }
}

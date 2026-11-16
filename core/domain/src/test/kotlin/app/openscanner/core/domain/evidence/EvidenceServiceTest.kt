// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.evidence

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.export.EvidenceZipExporter
import app.openscanner.core.domain.export.ExportException
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportPage
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.evidence.CounterSigner
import app.openscanner.core.evidence.EvidenceManifest
import app.openscanner.core.evidence.EvidenceProblem
import app.openscanner.core.evidence.EvidenceSigner
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.Ids
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Sealing an evidence document, checking it later, and the export that carries the record (M1 1.23-02..04), over the real
 * repository and file store with a software key standing in for the phone's (the phone's is checked on a device).
 */
class EvidenceServiceTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val store = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(
            store.documents, store.pages, store.versions, temp.store, dispatchers,
            search = store.search, ocrResults = store.ocrResults,
        )
    }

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

    private val service by lazy {
        EvidenceService(
            documents = repository,
            fileStore = temp.store,
            signer = SoftwareSigner(),
            app = { EvidenceManifest.AppInfo("OpenScanner", "1.0.0", 10000) },
            device = { EvidenceManifest.DeviceInfo("Acme", "Phone-1", 36) },
            dispatchers = dispatchers,
            now = { Instant.parse("2026-10-09T09:41:07Z") },
        )
    }

    private suspend fun document(type: DocumentType, pages: Int, draft: Boolean = false): Document {
        val doc = repository.create(title = "Site visit", docType = type, isDraft = draft)
        repeat(pages) { addPage(doc, it) }
        return doc
    }

    private suspend fun addPage(doc: Document, index: Int) {
        val id = Ids.page()
        val file = temp.store.originalFile(doc.id, id).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(64) { (it + index * 7).toByte() })
        }
        repository.addPage(doc.id, file.absolutePath, "h$index", "capture", pageId = id, width = 10, height = 10)
    }

    private suspend fun exportPages(doc: Document) =
        repository.pages(doc.id).map { ExportPage(it.index, ByteArray(0), 10, 10) }

    /** A counter-signer on a phone with no screen lock: it has no key to make, and says so. */
    private class NoLockCounterSigner : CounterSigner {
        override fun unavailable(): CounterSigner.Unavailable = CounterSigner.Unavailable.NO_SCREEN_LOCK
        override fun sign(data: ByteArray): ByteArray = error("no key without a screen lock")
        override fun publicKeyDer(): ByteArray = ByteArray(0)
    }

    @Test
    fun countersigning_on_a_phone_with_no_screen_lock_says_so_rather_than_that_signing_failed() = runTest {
        val doc = document(DocumentType.EVIDENCE, 2)
        assertThat(service.seal(doc.id).isSuccess).isTrue()
        val noLock = EvidenceService(
            documents = repository,
            fileStore = temp.store,
            signer = SoftwareSigner(),
            app = { EvidenceManifest.AppInfo("OpenScanner", "1.0.0", 10000) },
            device = { EvidenceManifest.DeviceInfo("Acme", "Phone-1", 36) },
            dispatchers = dispatchers,
            now = { Instant.parse("2026-10-09T09:41:07Z") },
            counterSigner = NoLockCounterSigner(),
        )

        val refused = noLock.countersign(doc.id)

        assertThat(refused.errorOrNull()?.messageKey).isEqualTo("evidence_countersign_no_lock")
    }

    @Test
    fun a_finished_evidence_document_is_sealed_once_and_the_record_holds() = runTest {
        val doc = document(DocumentType.EVIDENCE, 2)

        assertThat(service.sealIfNeeded(doc.id)).isTrue()
        assertThat(service.sealIfNeeded(doc.id)).isFalse()

        val verdict = service.verify(doc.id)!!
        assertThat(verdict.valid).isTrue()
        assertThat(verdict.manifest!!.pages).hasSize(2)
        assertThat(verdict.manifest!!.device.model).isEqualTo("Phone-1")
        assertThat(verdict.keyFingerprint).isEqualTo(service.ownKeyFingerprint())
    }

    @Test
    fun a_draft_and_an_ordinary_document_are_not_sealed() = runTest {
        val draft = document(DocumentType.EVIDENCE, 1, draft = true)
        val plain = document(DocumentType.UNKNOWN, 1)

        assertThat(service.sealIfNeeded(draft.id)).isFalse()
        assertThat(service.sealIfNeeded(plain.id)).isFalse()
        assertThat(service.verify(draft.id)).isNull()
        assertThat(service.verify(plain.id)).isNull()
    }

    @Test
    fun changing_an_original_after_sealing_is_found_and_so_is_a_page_added_later() = runTest {
        val doc = document(DocumentType.EVIDENCE, 2)
        service.sealIfNeeded(doc.id)
        val first = File(repository.pages(doc.id)[0].originalPath)
        first.writeBytes(first.readBytes().also { it[3] = (it[3] + 1).toByte() })

        val changed = service.verify(doc.id)!!
        assertThat(changed.valid).isFalse()
        assertThat(changed.problems).containsExactly(EvidenceProblem.PageChanged("pages/page-001.jpg"))

        first.writeBytes(ByteArray(64) { it.toByte() })
        addPage(doc, 9)
        val added = service.verify(doc.id)!!
        assertThat(added.problems).contains(EvidenceProblem.PageExtra("pages/page-003.jpg"))
    }

    @Test
    fun a_seal_whose_original_has_gone_fails_and_does_not_throw_into_the_pipeline_that_seals_it() = runTest {
        val doc = document(DocumentType.EVIDENCE, 2)
        File(repository.pages(doc.id)[0].originalPath).delete()

        assertThat(service.seal(doc.id).isSuccess).isFalse()
        assertThat(service.sealIfNeeded(doc.id)).isFalse()
        assertThat(service.bundleOf(doc.id)).isNull()
    }

    @Test
    fun a_page_taken_from_the_middle_is_reported_missing_and_the_pages_after_it_are_not_called_altered() = runTest {
        val doc = document(DocumentType.EVIDENCE, 3)
        service.sealIfNeeded(doc.id)
        repository.deletePage(repository.pages(doc.id)[1].id)

        val verdict = service.verify(doc.id)!!

        assertThat(verdict.problems).containsExactly(EvidenceProblem.PageMissing("pages/page-002.jpg"))
    }

    @Test
    fun an_export_after_the_first_page_was_taken_out_still_checks_out_with_only_that_page_missing() = runTest {
        val doc = document(DocumentType.EVIDENCE, 3)
        service.sealIfNeeded(doc.id)
        repository.deletePage(repository.pages(doc.id)[0].id)
        val target = File(temp.filesDir, "out/gap.zip").absolutePath
        val artifact = EvidenceZipExporter(service, dispatchers)
            .export(doc, exportPages(doc), ExportSpec(ExportFormat.EVIDENCE), target)

        val verdict = File(artifact.path).inputStream().use { service.verifyExport(it) }!!

        assertThat(verdict.problems).containsExactly(EvidenceProblem.PageMissing("pages/page-001.jpg"))
    }

    @Test
    fun the_note_taken_at_capture_goes_into_the_signed_record() = runTest {
        val doc = document(DocumentType.EVIDENCE, 1)
        val place = EvidenceManifest.LocationInfo(51.5007, -0.1246, 12f, "2026-10-09T09:41:05Z")
        service.note(doc.id, place, stamp = true)

        service.sealIfNeeded(doc.id)

        val manifest = service.verify(doc.id)!!.manifest!!
        assertThat(manifest.location).isEqualTo(place)
        assertThat(manifest.stamp).isTrue()
        assertThat(service.noteOf(doc.id)!!.stamp).isTrue()
    }

    @Test
    fun an_export_carries_the_originals_and_the_record_and_checks_out_on_its_own() = runTest {
        val doc = document(DocumentType.EVIDENCE, 2)
        service.sealIfNeeded(doc.id)
        val target = File(temp.filesDir, "out/site.zip").absolutePath

        val artifact = EvidenceZipExporter(service, dispatchers)
            .export(doc, exportPages(doc), ExportSpec(ExportFormat.EVIDENCE), target)

        assertThat(artifact.format).isEqualTo(ExportFormat.EVIDENCE)
        ZipFile(artifact.path).use { zip ->
            assertThat(zip.entries().asSequence().map { it.name }.toList()).containsExactly(
                "pages/page-001.jpg",
                "pages/page-002.jpg",
                "evidence/manifest.json",
                "evidence/manifest.sig",
                "evidence/manifest.pub",
                "evidence/attestation.pem",
            )
        }
        val verdict = File(artifact.path).inputStream().use { service.verifyExport(it) }!!
        assertThat(verdict.valid).isTrue()
    }

    @Test
    fun an_export_with_a_page_changed_or_added_does_not_check_out() = runTest {
        val doc = document(DocumentType.EVIDENCE, 2)
        service.sealIfNeeded(doc.id)
        val target = File(temp.filesDir, "out/site.zip").absolutePath
        val artifact = EvidenceZipExporter(service, dispatchers)
            .export(doc, exportPages(doc), ExportSpec(ExportFormat.EVIDENCE), target)

        val changed = rewrite(File(artifact.path)) { name, bytes ->
            if (name == "pages/page-002.jpg") bytes.also { it[0] = (it[0] + 1).toByte() } else bytes
        }
        assertThat(service.verifyExport(ByteArrayInputStream(changed))!!.problems)
            .containsExactly(EvidenceProblem.PageChanged("pages/page-002.jpg"))

        val added = rewrite(File(artifact.path), extra = "pages/page-003.jpg" to ByteArray(8)) { _, bytes -> bytes }
        assertThat(service.verifyExport(ByteArrayInputStream(added))!!.problems)
            .containsExactly(EvidenceProblem.PageExtra("pages/page-003.jpg"))

        val tamperedRecord = rewrite(File(artifact.path)) { name, bytes ->
            if (name ==
                "evidence/manifest.json"
            )
                bytes.toString(Charsets.UTF_8).replace("Phone-1", "Phone-2").toByteArray()
            else
                bytes
        }
        assertThat(service.verifyExport(ByteArrayInputStream(tamperedRecord))!!.problems)
            .contains(EvidenceProblem.SignatureInvalid)
    }

    @Test
    fun a_document_that_was_never_sealed_has_no_evidence_to_export_and_a_plain_zip_is_not_a_record() = runTest {
        val doc = document(DocumentType.EVIDENCE, 1)
        val target = File(temp.filesDir, "out/none.zip").absolutePath

        val exporter = EvidenceZipExporter(service, dispatchers)
        val spec = ExportSpec(ExportFormat.EVIDENCE)
        val failure = runCatching { exporter.export(doc, exportPages(doc), spec, target) }.exceptionOrNull()

        assertThat(failure).isInstanceOf(ExportException::class.java)
        val plain = rewrite(null, extra = "a.txt" to ByteArray(3)) { _, bytes -> bytes }
        assertThat(service.verifyExport(ByteArrayInputStream(plain))).isNull()
    }

    @Test
    fun a_cut_off_zip_is_answered_with_no_record_rather_than_an_exception() = runTest {
        val whole = rewrite(null, extra = "a.txt" to ByteArray(4096) { it.toByte() }) { _, bytes -> bytes }
        val cut = whole.copyOf(whole.size / 2)

        assertThat(service.verifyExport(ByteArrayInputStream(cut))).isNull()
    }

    /** A copy of [source] (or an empty ZIP) with every entry passed through [change], and [extra] appended. */
    private fun rewrite(
        source: File?,
        extra: Pair<String, ByteArray>? = null,
        change: (String, ByteArray) -> ByteArray,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            source?.inputStream()?.let(::ZipInputStream)?.use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    zip.putNextEntry(ZipEntry(entry.name))
                    zip.write(change(entry.name, input.readBytes()))
                    zip.closeEntry()
                }
            }
            extra?.let { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
}

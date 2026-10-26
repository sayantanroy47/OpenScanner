// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.evidence

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.evidence.EvidenceService
import app.openscanner.core.domain.export.EvidenceZipExporter
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportPage
import app.openscanner.core.domain.export.ExportSpec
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Instant

/** The verify screen's rules: a document's own record, a file the person chose, and what each says (M1 1.23-04). */
@OptIn(ExperimentalCoroutinesApi::class)
class VerifyViewModelTest {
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

    @Before
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun resetMain() = Dispatchers.resetMain()

    private suspend fun evidenceDocument(sealed: Boolean = true): Document {
        val doc = repository.create(title = "Site visit", docType = DocumentType.EVIDENCE, isDraft = false)
        repeat(2) { index ->
            val id = Ids.page()
            val file = temp.store.originalFile(doc.id, id).apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(64) { (it + index).toByte() })
            }
            repository.addPage(doc.id, file.absolutePath, "h$index", "capture", pageId = id, width = 10, height = 10)
        }
        if (sealed) service.sealIfNeeded(doc.id)
        return doc
    }

    @Test
    fun it_opens_on_the_documents_record_and_says_it_holds_and_whose_key_signed_it() = runTest {
        val doc = evidenceDocument()

        val state = VerifyViewModel(doc.id, service).uiState.value

        assertThat(state.checking).isFalse()
        assertThat(state.hasRecord).isTrue()
        assertThat(state.valid).isTrue()
        assertThat(state.signedByThisPhone).isTrue()
        assertThat(state.manifest!!.pages).hasSize(2)
        assertThat(state.ofExport).isFalse()
    }

    @Test
    fun a_page_changed_since_signing_is_reported_by_name_when_it_is_checked_again() = runTest {
        val doc = evidenceDocument()
        val viewModel = VerifyViewModel(doc.id, service)
        val first = File(repository.pages(doc.id)[0].originalPath)
        first.writeBytes(first.readBytes().also { it[1] = (it[1] + 1).toByte() })

        viewModel.onAction(VerifyAction.Recheck)

        val state = viewModel.uiState.value
        assertThat(state.valid).isFalse()
        assertThat(state.problems).containsExactly(EvidenceProblem.PageChanged("pages/page-001.jpg"))
    }

    @Test
    fun a_document_that_was_never_sealed_has_no_record_to_check() = runTest {
        val doc = evidenceDocument(sealed = false)

        val state = VerifyViewModel(doc.id, service).uiState.value

        assertThat(state.checking).isFalse()
        assertThat(state.hasRecord).isFalse()
        assertThat(state.valid).isFalse()
    }

    @Test
    fun a_file_chosen_is_checked_against_its_own_hashes_and_one_that_cannot_be_opened_is_no_record() = runTest {
        val doc = evidenceDocument()
        val viewModel = VerifyViewModel(doc.id, service)
        val pages = repository.pages(doc.id).map { ExportPage(it.index, ByteArray(0), 10, 10) }
        val target = File(temp.filesDir, "out/site.zip").absolutePath
        val artifact = EvidenceZipExporter(service, dispatchers)
            .export(doc, pages, ExportSpec(ExportFormat.EVIDENCE), target)

        viewModel.onAction(VerifyAction.CheckExport { File(artifact.path).inputStream() })

        // The chosen file is opened off the main thread, so the verdict is waited for.
        val checked = viewModel.uiState.first { !it.checking }
        assertThat(checked.ofExport).isTrue()
        assertThat(checked.valid).isTrue()
        assertThat(checked.signedByThisPhone).isTrue()

        viewModel.onAction(VerifyAction.CheckExport { null })
        val unopened = viewModel.uiState.first { !it.checking }

        assertThat(unopened.hasRecord).isFalse()
        assertThat(unopened.ofExport).isTrue()

        viewModel.onAction(VerifyAction.Recheck)

        assertThat(viewModel.uiState.value.ofExport).isFalse()
        assertThat(viewModel.uiState.value.valid).isTrue()
    }

    @Test
    fun a_damaged_file_chosen_as_an_export_is_no_record_and_does_not_crash_the_screen() = runTest {
        val doc = evidenceDocument()
        val viewModel = VerifyViewModel(doc.id, service)

        viewModel.onAction(VerifyAction.CheckExport { "PK\u0003\u0004 cut short".byteInputStream() })
        val damaged = viewModel.uiState.first { !it.checking }

        assertThat(damaged.hasRecord).isFalse()
        assertThat(damaged.ofExport).isTrue()
    }
}

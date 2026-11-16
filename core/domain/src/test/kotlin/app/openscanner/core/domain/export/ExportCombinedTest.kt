// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.OsError
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.doc
import app.openscanner.core.testing.seed
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfInPlaceResult
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPageInfo
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfTextLine
import app.openscanner.engine.pdf.PdfWriteResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * Several documents as one PDF, or as a set of files (A10a-010): the pages come in the order given with an outline entry per document,
 * a cached combine is not written again, a document that cannot be read fails the whole combine, and a set keeps each file's document.
 *
 * The documents are PDF documents, so each part is its own file and needs no page renderer.
 */
class ExportCombinedTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }
    private val editor = RecordingEditor()

    private fun exports() = ExportDocument(
        ExporterRegistry(emptyList()),
        temp.store,
        PageSource { _, _, _ -> emptyList() },
        dispatchers,
        pdfEditor = editor,
        documents = repository,
    )

    /** Seeds two PDF documents with their own files: "Lease" of 2 pages, "Receipt" of 3. */
    private suspend fun seedTwo(): Pair<SharedDocument, SharedDocument> {
        store.seed(
            documents = listOf(
                doc("lease", title = "Lease", pageCount = 2).copy(kind = "PDF"),
                doc("receipt", title = "Receipt", pageCount = 3).copy(kind = "PDF"),
            ),
        )
        temp.store.pdfOriginal(DocumentId("lease")).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(4_000) { 1 })
        }
        temp.store.pdfOriginal(DocumentId("receipt")).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(6_000) { 2 })
        }
        val lease = repository.document(DocumentId("lease"))!!
        val receipt = repository.document(DocumentId("receipt"))!!
        return SharedDocument(lease, 2) to SharedDocument(receipt, 3)
    }

    @Test
    fun the_pages_come_in_the_order_given_with_one_outline_entry_per_document() = runTest {
        val (lease, receipt) = seedTwo()

        val artifact = exports().exportCombined(
            listOf(receipt, lease),
            ExportSpec(ExportFormat.PDF),
            nameSuffix = " and 1 more",
        ).getOrThrow()

        val assembly = editor.assemblies.single()
        assertThat(assembly.sources.map { it.pages.size }).containsExactly(3, 2).inOrder()
        assertThat(assembly.bookmarks.map { it.title }).containsExactly("Receipt", "Lease").inOrder()
        assertThat(assembly.bookmarks.map { it.pageIndex }).containsExactly(0, 3).inOrder()
        assertThat(artifact.displayName).startsWith("Receipt")
        assertThat(artifact.displayName).endsWith(" and 1 more.pdf")
    }

    @Test
    fun a_repeated_combine_is_served_from_the_cache() = runTest {
        val (lease, receipt) = seedTwo()
        val spec = ExportSpec(ExportFormat.PDF)

        val first = exports().exportCombined(listOf(lease, receipt), spec).getOrThrow()
        val second = exports().exportCombined(listOf(lease, receipt), spec).getOrThrow()

        assertThat(second.path).isEqualTo(first.path)
        assertThat(editor.assemblies).hasSize(1)
    }

    @Test
    fun a_different_order_is_a_different_file() = runTest {
        val (lease, receipt) = seedTwo()

        val forward = exports().exportCombined(listOf(lease, receipt), ExportSpec(ExportFormat.PDF)).getOrThrow()
        val backward = exports().exportCombined(listOf(receipt, lease), ExportSpec(ExportFormat.PDF)).getOrThrow()

        assertThat(backward.path).isNotEqualTo(forward.path)
    }

    @Test
    fun a_protected_document_fails_the_whole_combine_and_no_combined_file_is_left() = runTest {
        val (lease, receipt) = seedTwo()
        editor.protectedContent = 2

        val result = exports().exportCombined(listOf(lease, receipt), ExportSpec(ExportFormat.PDF))

        assertThat(result.errorOrNull()).isEqualTo(OsError.Failed("export_pdf_protected"))
        assertThat(editor.assemblies).isEmpty()
    }

    @Test
    fun a_masked_copy_of_a_pdf_document_is_refused_rather_than_sent_unmasked() = runTest {
        val (lease, _) = seedTwo()
        val mask = PageMask(0, emptyList())

        val result = exports().export(lease.document, ExportSpec(ExportFormat.PDF, masks = listOf(mask)))

        assertThat(result.errorOrNull()).isEqualTo(OsError.Failed("export_masked_format"))
    }

    @Test
    fun a_separate_set_keeps_each_document_as_its_own_named_file() = runTest {
        val (lease, receipt) = seedTwo()

        val artifact = exports().exportSeparate(listOf(lease, receipt), ExportSpec(ExportFormat.PDF)).getOrThrow()

        assertThat(artifact.parts).isEqualTo(2)
        assertThat(File(artifact.path).listFiles()!!.map { it.name }).containsExactly("Lease.pdf", "Receipt.pdf")
    }

    @Test
    fun a_set_of_page_folders_names_each_page_after_its_document_once() = runTest {
        store.seed(documents = listOf(doc("memo", title = "Memo", pageCount = 2), doc("note", title = "Note", pageCount = 1)))
        val pages = PageSource { document, _, _ ->
            List(document.pageCount) { ExportPage(it, ByteArray(16) { 7 }, 10, 10) }
        }
        val pipeline = ExportDocument(ExporterRegistry(listOf(JpegExporter(dispatchers))), temp.store, pages, dispatchers)
        val memo = SharedDocument(repository.document(DocumentId("memo"))!!, 2)
        val note = SharedDocument(repository.document(DocumentId("note"))!!, 1)

        val artifact = pipeline.exportSeparate(listOf(memo, note), ExportSpec(ExportFormat.JPG)).getOrThrow()

        // Was "Memo - Memo_001.jpg": the title twice, which a long title took past the 255 bytes a file name may have.
        assertThat(File(artifact.path).listFiles()!!.map { it.name })
            .containsExactly("Memo_001.jpg", "Memo_002.jpg", "Note_001.jpg")
    }

    /**
     * Reads each file's page count from its size (2 000 bytes a page), records every assembly, and refuses a file whose first byte is
     * [protectedContent] the way a real editor refuses a password-protected one.
     */
    private inner class RecordingEditor : PdfEditor {
        val assemblies = mutableListOf<PdfAssembly>()
        var protectedContent: Byte? = null

        override suspend fun inspect(path: String, password: String?): PdfOpenResult {
            val file = File(path)
            if (protectedContent != null && file.readBytes().firstOrNull() == protectedContent) return PdfOpenResult.PasswordRequired
            val count = (file.length() / 2_000).toInt()
            return PdfOpenResult.Opened(
                PdfInfo(
                    pageCount = count,
                    pages = List(count) { PdfPageInfo(widthPt = 612f, heightPt = 792f, rotation = 0) },
                    bookmarks = emptyList(),
                    encrypted = false,
                    permissions = PdfPermissions.ALL,
                ),
            )
        }

        override suspend fun assemble(assembly: PdfAssembly): PdfWriteResult {
            assemblies += assembly
            val target = File(assembly.destination)
            target.parentFile?.mkdirs()
            target.writeBytes(ByteArray(1_000 * assembly.sources.sumOf { it.pages.size }))
            return PdfWriteResult.Written(target.absolutePath, target.length())
        }

        override suspend fun editInPlace(path: String, password: String?, pages: List<PdfSourcePage>): PdfInPlaceResult =
            error("not used by this test")

        override suspend fun images(path: String, password: String?): PdfReadResult<List<PdfImageInfo>> = error("not used by this test")

        override suspend fun textLines(path: String, password: String?, pageIndex: Int): PdfReadResult<List<PdfTextLine>> =
            error("not used by this test")

        override suspend fun editContent(path: String, password: String?, edits: List<PdfContentEdit>): PdfContentResult =
            error("not used by this test")
    }
}

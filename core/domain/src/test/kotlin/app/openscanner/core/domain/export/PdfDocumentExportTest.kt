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
import app.openscanner.engine.pdf.PdfColorMode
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
 * A PDF document through the export pipeline (A4-D3, A4-D4, A10-104): the whole file is sent as it is, a page range is written as a
 * PDF of those pages, a size cap the file is over is met by compressing it, a protected file is not rewritten, and the default
 * export's size is recorded for the Files app.
 *
 * The editor is a fake whose output size follows the compression: 10 000 bytes a page uncompressed, less as the DPI falls.
 */
class PdfDocumentExportTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }
    private val editor = SizedEditor()
    private val id = DocumentId("pdf")

    private fun exports(withEditor: Boolean = true) = ExportDocument(
        ExporterRegistry(emptyList()),
        temp.store,
        PageSource { _, _, _ -> emptyList() },
        dispatchers,
        pdfEditor = editor.takeIf { withEditor },
        documents = repository,
    )

    private suspend fun seedPdf(pages: Int = 4, bytes: Int = 40_000): Document {
        store.seed(documents = listOf(doc("pdf", title = "Lease", pageCount = pages).copy(kind = "PDF")))
        editor.pageCount = pages
        temp.store.pdfOriginal(id).apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(bytes) { 3 })
        }
        return repository.document(id)!!
    }

    @Test
    fun the_whole_file_with_no_cap_is_sent_as_it_is_without_the_writer() = runTest {
        val document = seedPdf()

        val artifact = exports().export(document, ExportSpec(ExportFormat.PDF)).getOrThrow()

        assertThat(File(artifact.path).readBytes()).isEqualTo(temp.store.pdfOriginal(id).readBytes())
        assertThat(editor.assemblies).isEmpty()
        assertThat(artifact.displayName).isEqualTo("Lease.pdf")
    }

    @Test
    fun a_page_range_is_written_as_a_pdf_of_those_pages_not_ignored() = runTest {
        val document = seedPdf()

        val artifact = exports().export(document, ExportSpec(ExportFormat.PDF, pageRange = PageRange.Span(2, 3))).getOrThrow()

        val written = editor.assemblies.single()
        assertThat(written.sources.single().pages.map { it.index }).containsExactly(1, 2).inOrder()
        assertThat(artifact.sizeBytes).isEqualTo(20_000L)
    }

    @Test
    fun without_a_writer_a_page_range_is_refused_not_ignored() = runTest {
        val document = seedPdf()

        val result = exports(withEditor = false).export(document, ExportSpec(ExportFormat.PDF, pageRange = PageRange.Single(0)))

        assertThat(result.errorOrNull()).isEqualTo(OsError.Failed("export_pdf_range_unavailable"))
    }

    @Test
    fun a_cap_the_file_is_over_is_met_by_compressing_it() = runTest {
        val document = seedPdf()

        val artifact = exports().export(document, ExportSpec(ExportFormat.PDF, maxBytes = 25_000L)).getOrThrow()

        assertThat(artifact.sizeBytes).isAtMost(25_000L)
        assertThat(artifact.missedCap).isFalse()
        assertThat(editor.assemblies.last().compression).isNotNull()
    }

    @Test
    fun a_cap_no_setting_reaches_is_missed_with_the_smallest_copy_not_the_original() = runTest {
        val document = seedPdf()

        val artifact = exports().export(document, ExportSpec(ExportFormat.PDF, maxBytes = 100L)).getOrThrow()

        assertThat(artifact.missedCap).isTrue()
        assertThat(artifact.sizeBytes).isLessThan(40_000L)
    }

    @Test
    fun a_protected_file_is_not_rewritten_for_a_range() = runTest {
        val document = seedPdf()
        editor.encrypted = true

        val result = exports().export(document, ExportSpec(ExportFormat.PDF, pageRange = PageRange.Single(0)))

        assertThat(result.errorOrNull()).isEqualTo(OsError.Failed("export_pdf_protected"))
        assertThat(editor.assemblies).isEmpty()
    }

    @Test
    fun the_default_export_records_its_size_and_a_range_does_not() = runTest {
        val document = seedPdf()

        exports().export(document, ExportSpec(ExportFormat.PDF, pageRange = PageRange.Single(0))).getOrThrow()
        assertThat(repository.document(id)!!.exportSizeBytes).isNull()

        val whole = exports().export(document, ExportSpec(ExportFormat.PDF, filename = "{title}")).getOrThrow()
        assertThat(repository.document(id)!!.exportSizeBytes).isEqualTo(whole.sizeBytes)
    }

    /** Writes a file whose size follows the pages and the compression, as a real writer's roughly does. */
    private class SizedEditor : PdfEditor {
        val assemblies = mutableListOf<PdfAssembly>()
        var pageCount = 4
        var encrypted = false

        override suspend fun inspect(path: String, password: String?): PdfOpenResult = PdfOpenResult.Opened(
            PdfInfo(
                pageCount = pageCount,
                pages = List(pageCount) { PdfPageInfo(widthPt = 612f, heightPt = 792f, rotation = 0) },
                bookmarks = emptyList(),
                encrypted = encrypted,
                permissions = PdfPermissions.ALL,
            ),
        )

        override suspend fun assemble(assembly: PdfAssembly): PdfWriteResult {
            assemblies += assembly
            val pages = assembly.sources.sumOf { it.pages.size }
            val compression = assembly.compression
            val perPage = when {
                compression == null -> 10_000
                compression.colorMode == PdfColorMode.BLACK_AND_WHITE -> 2_000
                else -> compression.maxDpi * compression.jpegQuality / 3
            }
            val target = File(assembly.destination)
            target.parentFile?.mkdirs()
            target.writeBytes(ByteArray(perPage * pages))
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

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.importing

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.document.pdfIndexId
import app.openscanner.core.data.document.pdfPageIndexId
import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Point
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.MatchingSearchDao
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.OcrWord
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.TextRecognizer
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.RasterizedPage
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * An imported PDF's own text in the search index (A9-D02, X7-013): page by page, under the rows search opens, named from its first
 * pages, its pages without text left for OCR, and read again only when its file changed.
 */
class PdfTextIndexTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    @get:Rule
    val folder = TemporaryFolder()

    private val store = FakeDocumentStore()
    private val search = MatchingSearchDao()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers, search = search)
    }

    /** One line of text a page, each character a box in points, as the engine gives them. */
    private fun page(text: String): PdfPageText {
        if (text.isEmpty()) return PdfPageText.EMPTY
        val codePoints = (text + "\n").map { it.code }.toIntArray()
        val boxes = FloatArray(codePoints.size * 4)
        for (i in codePoints.indices) {
            if (codePoints[i] == PdfPageText.NEWLINE) continue
            boxes[4 * i] = 40f + i * 6f
            boxes[4 * i + 1] = 60f
            boxes[4 * i + 2] = 46f + i * 6f
            boxes[4 * i + 3] = 72f
        }
        return PdfPageText(codePoints, boxes)
    }

    private class FakePdf(private val texts: List<PdfPageText>, private val failAt: Int? = null) : PdfDocument {
        var closed = false
        val read = mutableListOf<Int>()
        override val pageCount: Int get() = texts.size

        override suspend fun pageSize(index: Int): PdfSize = PdfSize(595f, 842f)

        override suspend fun pageLabel(index: Int): String = (index + 1).toString()

        override suspend fun outline(): List<PdfOutlineItem> = emptyList()

        override suspend fun links(index: Int): List<PdfLink> = emptyList()

        override suspend fun renderTile(request: TileRequest): RenderedTile? = null

        override suspend fun pageText(index: Int): PdfPageText {
            if (index == failAt) throw CancellationException("stopped")
            read += index
            return texts[index]
        }

        override suspend fun close() {
            closed = true
        }
    }

    private class FakeEngine(var pdf: FakePdf? = null, var refusal: PdfOpenFailure? = null) : PdfEngine {
        var opened = 0

        override suspend fun open(source: PdfSource, password: String?): PdfDocument {
            opened++
            refusal?.let { throw PdfOpenException(it) }
            return pdf!!
        }
    }

    private class Recognizer(private val words: String) : TextRecognizer {
        override val engine: String = "test"
        override val engineVersion: String = "1"
        override val isAvailable: Boolean = true
        override val supportedLanguages: Set<String> = emptySet()

        override suspend fun recognize(request: OcrRequest): OcrOutcome = OcrOutcome.Recognised(
            OcrPageResult(
                pageId = request.pageId,
                lines = listOf(
                    OcrLine(
                        listOf(
                            OcrWord(
                                text = words,
                                corners = listOf(Point(0.1f, 0.1f), Point(0.5f, 0.1f), Point(0.5f, 0.15f), Point(0.1f, 0.15f)),
                                confidence = 0.9f,
                            ),
                        ),
                    ),
                ),
                languageTag = "en",
                engine = "test",
                engineVersion = "1",
            ),
        )
    }

    private val rasterizer = object : DocumentRasterizer {
        override suspend fun pageCount(file: File): Int = 0

        override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage =
            RasterizedPage(byteArrayOf(1, 2, 3), 10, 10)
    }

    private val named = mutableListOf<Triple<DocumentId, List<ExtractionPage>, Boolean>>()
    private var ocrAsked = 0

    private fun index(engine: PdfEngine, recognizer: TextRecognizer? = null) = PdfTextIndex(
        repository = repository,
        engine = engine,
        dispatchers = dispatchers,
        naming = { id, pages, mayRename -> named += Triple(id, pages, mayRename) },
        onOcrNeeded = { ocrAsked++ },
        rasterizer = rasterizer,
        recognizers = RecognizerRegistry(listOfNotNull(recognizer)),
        languages = { listOf("en") },
    )

    private suspend fun pdfDocument(title: String, pages: Int): Document {
        val source = folder.newFile().apply { writeBytes("%PDF-1.7".toByteArray()) }
        return repository.createPdfDocument(title, source, pages, cover = null)!!
    }

    private fun textOf(pageId: String): String? = search.rows.firstOrNull { it.pageId == pageId }?.text

    @Test
    fun every_page_s_words_are_indexed_under_the_rows_search_opens() = runTest {
        val document = pdfDocument("Lease agreement", pages = 3)
        val engine = FakeEngine(FakePdf(listOf(page("Lease between the parties"), page("Rent is due monthly"), page("Signed"))))

        val result = index(engine).index(document.id)

        assertThat(result).isEqualTo(PdfTextResult.INDEXED)
        // Page 1 shares the title row, which the PDF always had; the later pages have rows of their own.
        assertThat(textOf(pdfIndexId(document.id))).isEqualTo("Lease between the parties")
        assertThat(textOf(pdfPageIndexId(document.id, 1))).isEqualTo("Rent is due monthly")
        assertThat(textOf(pdfPageIndexId(document.id, 2))).isEqualTo("Signed")
        assertThat(search.rows.filter { it.documentId == document.id.value }.map { it.title }.distinct()).containsExactly("Lease agreement")
        assertThat(engine.pdf!!.closed).isTrue()
    }

    @Test
    fun progress_is_told_a_page_at_a_time() = runTest {
        val document = pdfDocument("Report", pages = 2)
        val told = mutableListOf<Pair<Int, Int>>()

        index(FakeEngine(FakePdf(listOf(page("One"), page("Two"))))).index(document.id) { done, total -> told += done to total }

        assertThat(told).containsExactly(1 to 2, 2 to 2).inOrder()
    }

    @Test
    fun a_machine_s_file_name_may_be_replaced_and_a_person_s_is_kept() = runTest {
        // The first pages, with their boxes, go to naming; the title may change only when it reads as a machine's.
        val scanned = pdfDocument("scan_0012", pages = 1)
        val chosen = pdfDocument("Lease agreement", pages = 1)
        val engine = FakeEngine(FakePdf(listOf(page("Invoice 2026-10-29"))))
        val index = index(engine)

        index.index(scanned.id)
        index.index(chosen.id)

        assertThat(named.map { it.first to it.third }).containsExactly(scanned.id to true, chosen.id to false).inOrder()
        val words = named.first().second.single().text.words
        assertThat(words.map { it.text }).containsExactly("Invoice", "2026-10-29").inOrder()
        assertThat(words.all { it.hasUsableBox && it.confidence == 1f }).isTrue()
    }

    @Test
    fun a_scanned_pdf_leaves_its_pages_for_ocr_and_asks_for_the_background_reading() = runTest {
        val document = pdfDocument("scan_0001", pages = 2)

        val result = index(FakeEngine(FakePdf(listOf(page(""), page(""))))).index(document.id)

        assertThat(result).isEqualTo(PdfTextResult.NO_TEXT)
        assertThat(PdfTextMark.decode(repository.pdfTextMark(document.id))!!.ocrPending).containsExactly(0, 1).inOrder()
        assertThat(ocrAsked).isEqualTo(1)
        // The title row stays, so the PDF is still found by its name.
        assertThat(textOf(pdfIndexId(document.id))).isEqualTo("")
        assertThat(named).isEmpty()
    }

    @Test
    fun ocr_reads_the_pages_left_for_it_indexes_them_and_names_a_scanned_pdf() = runTest {
        val document = pdfDocument("scan_0001", pages = 2)
        val index = index(FakeEngine(FakePdf(listOf(page(""), page("")))), recognizer = Recognizer("Electricity bill"))
        index.index(document.id)
        assertThat(index.pendingOcrPages()).isEqualTo(2)

        val read = index.readPending()

        assertThat(read).isEqualTo(2)
        assertThat(textOf(pdfIndexId(document.id))).isEqualTo("Electricity bill")
        assertThat(textOf(pdfPageIndexId(document.id, 1))).isEqualTo("Electricity bill")
        assertThat(index.pendingOcrPages()).isEqualTo(0)
        assertThat(named.single().third).isTrue()
    }

    @Test
    fun a_stopped_ocr_run_goes_on_from_where_it_stopped() = runTest {
        val document = pdfDocument("scan_0001", pages = 3)
        val index = index(FakeEngine(FakePdf(listOf(page(""), page(""), page("")))), recognizer = Recognizer("Words"))
        index.index(document.id)
        var asked = 0

        index.readPending(shouldContinue = { asked++ < 2 })

        assertThat(PdfTextMark.decode(repository.pdfTextMark(document.id))!!.ocrPending).containsExactly(1, 2).inOrder()
    }

    @Test
    fun catching_up_reads_a_pdf_once_and_again_only_when_its_file_changes() = runTest {
        val document = pdfDocument("Report", pages = 1)
        val engine = FakeEngine(FakePdf(listOf(page("First version"))))
        val index = index(engine)

        assertThat(index.catchUp()).isEqualTo(1)
        assertThat(index.catchUp()).isEqualTo(0)

        // A PDF tool rewrote the file: its text is read again.
        val file = repository.pdfFile(document.id)!!
        file.appendBytes(byteArrayOf(1))
        engine.pdf = FakePdf(listOf(page("Second version")))
        assertThat(index.catchUp()).isEqualTo(1)
        assertThat(textOf(pdfIndexId(document.id))).isEqualTo("Second version")
    }

    @Test
    fun a_file_that_lost_pages_loses_their_rows() = runTest {
        val document = pdfDocument("Report", pages = 3)
        val engine = FakeEngine(FakePdf(listOf(page("One"), page("Two"), page("Three"))))
        val index = index(engine)
        index.index(document.id)

        engine.pdf = FakePdf(listOf(page("One")))
        index.index(document.id)

        assertThat(textOf(pdfPageIndexId(document.id, 1))).isNull()
        assertThat(textOf(pdfPageIndexId(document.id, 2))).isNull()
    }

    @Test
    fun a_pdf_that_needs_a_password_keeps_its_title_and_is_not_tried_at_every_start() = runTest {
        val document = pdfDocument("Payslip", pages = 1)
        val engine = FakeEngine(refusal = PdfOpenFailure.PASSWORD_REQUIRED)
        val index = index(engine)

        assertThat(index.index(document.id)).isEqualTo(PdfTextResult.LOCKED)
        assertThat(index.catchUp()).isEqualTo(0)
        assertThat(engine.opened).isEqualTo(1)
        assertThat(textOf(pdfIndexId(document.id))).isEqualTo("")
    }

    @Test
    fun a_cancelled_read_keeps_what_it_indexed_and_is_read_again_later() = runTest {
        val document = pdfDocument("Report", pages = 3)
        val pdf = FakePdf(listOf(page("One"), page("Two"), page("Three")), failAt = 2)
        val index = index(FakeEngine(pdf))

        val thrown = runCatching { index.index(document.id) }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(CancellationException::class.java)
        assertThat(textOf(pdfPageIndexId(document.id, 1))).isEqualTo("Two")
        assertThat(repository.pdfTextMark(document.id)).isNull()
        assertThat(pdf.closed).isTrue()
    }

    @Test
    fun the_record_reads_back_as_it_was_written() {
        val mark = PdfTextMark(fileLength = 10, fileModified = 20, pages = 3, state = PdfTextState.READ, ocrPending = listOf(0, 2))

        assertThat(PdfTextMark.decode(mark.encode())).isEqualTo(mark)
        assertThat(PdfTextMark.decode("not a record")).isNull()
        assertThat(PdfTextMark.decode(null)).isNull()
    }

    @Test
    fun machine_names_are_told_from_names_a_person_chose() {
        listOf("scan_0012", "IMG_20261029_123456", "Document (3)", "untitled", "2026-10-29", "CamScanner 10-29-2026 14.05", "")
            .forEach { assertWithMessage(it).that(GeneratedNames.looksGenerated(it)).isTrue() }
        listOf("Lease agreement", "Invoice 4411", "Scan of passport", "Tax return 2025", "Document for Anna")
            .forEach { assertWithMessage(it).that(GeneratedNames.looksGenerated(it)).isFalse() }
    }
}

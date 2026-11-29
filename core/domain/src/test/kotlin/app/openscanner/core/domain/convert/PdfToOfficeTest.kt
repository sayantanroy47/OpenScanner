// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.core.domain.export.PageRange
import app.openscanner.core.model.Point
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.OcrWord
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.TextRecognizer
import app.openscanner.engine.ocr.layout.LayoutLine
import app.openscanner.engine.office.OfficeFormat
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.RasterizedPage
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

/** A PDF's pages made into an office document (M5 5.3): the pages chosen, the text read from the PDF, and what is refused. */
class PdfToOfficeTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val dispatchers = TestDispatchers(eager = true)

    /** A page of text: one line, "Hello world", with a box for each character, in points from the top-left corner. */
    private fun textPage(words: String): PdfPageText {
        val codePoints = (words + "\n").map { it.code }.toIntArray()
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

    private class FakePdfDocument(private val texts: List<PdfPageText>) : PdfDocument {
        var closed = false
        override val pageCount: Int get() = texts.size

        override suspend fun pageSize(index: Int): PdfSize = PdfSize(595f, 842f)

        override suspend fun pageLabel(index: Int): String = (index + 1).toString()

        override suspend fun outline(): List<PdfOutlineItem> = emptyList()

        override suspend fun links(index: Int): List<PdfLink> = emptyList()

        override suspend fun renderTile(request: TileRequest): RenderedTile? = null

        override suspend fun pageText(index: Int): PdfPageText = texts[index]

        override suspend fun close() {
            closed = true
        }
    }

    private class FakeEngine(val document: FakePdfDocument) : PdfEngine {
        override suspend fun open(source: PdfSource, password: String?): PdfDocument = document
    }

    private class FakeRasterizer(private val count: Int, private val refusal: PdfOpenFailure? = null) : DocumentRasterizer {
        var renders = 0

        override suspend fun pageCount(file: File): Int = count

        override suspend fun openFailure(file: File): PdfOpenFailure? = refusal

        override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? {
            renders++
            return RasterizedPage(byteArrayOf(1, 2, 3), 10, 10)
        }
    }

    private fun converter(
        rasterizer: DocumentRasterizer,
        document: FakePdfDocument,
        recognizers: RecognizerRegistry = RecognizerRegistry(emptyList()),
    ) = PdfToOffice(
        rasterizer = rasterizer,
        pdfEngine = FakeEngine(document),
        builder = OfficeDocumentBuilder(FigureCropper { _, _ -> null }),
        recognizers = recognizers,
        dispatchers = dispatchers,
        deviceLanguage = { "en-GB" },
    )

    private val input: File get() = File(folder.root, "report.pdf")

    @Test
    fun the_pages_are_counted_by_the_rasterizer() = runTest {
        val pages = converter(FakeRasterizer(count = 3), FakePdfDocument(emptyList())).pageCount(input)
        assertThat(pages).isEqualTo(3)
    }

    @Test
    fun a_pdf_with_text_is_written_as_one_document_named_from_its_name() = runTest {
        val document = FakePdfDocument(listOf(textPage("Hello world"), textPage("Second page")))
        val output = ByteArrayOutputStream()
        val written = converter(FakeRasterizer(2), document).export(
            input,
            "Report",
            OfficeFormat.JSON,
            PageRange.All,
            "2026-10-17T10:00:00Z",
            output,
        )
        assertThat(written.name).isEqualTo("Report.json")
        assertThat(written.mimeType).isEqualTo("application/json")
        val text = String(output.toByteArray(), Charsets.UTF_8)
        assertThat(text).contains("\"pageCount\": 2")
        assertThat(text).contains("Hello world")
        assertThat(text).contains("Second page")
    }

    @Test
    fun only_the_pages_chosen_are_written() = runTest {
        val document = FakePdfDocument(listOf(textPage("Hello world"), textPage("Second page"), textPage("Third page")))
        val output = ByteArrayOutputStream()
        converter(FakeRasterizer(3), document).export(
            input,
            "Report",
            OfficeFormat.JSON,
            PageRange.Single(1),
            "2026-10-17T10:00:00Z",
            output,
        )
        val text = String(output.toByteArray(), Charsets.UTF_8)
        assertThat(text).contains("\"pageCount\": 1")
        assertThat(text).contains("Second page")
        assertThat(text).doesNotContain("Hello world")
    }

    @Test
    fun the_document_is_closed_once_its_text_is_read() = runTest {
        val document = FakePdfDocument(listOf(textPage("Hello world")))
        converter(FakeRasterizer(1), document).export(
            input,
            "Report",
            OfficeFormat.JSON,
            PageRange.All,
            "2026-10-17T10:00:00Z",
            ByteArrayOutputStream(),
        )
        assertThat(document.closed).isTrue()
    }

    @Test
    fun a_pdf_with_text_but_no_figures_renders_no_page_picture() = runTest {
        val rasterizer = FakeRasterizer(1)
        converter(rasterizer, FakePdfDocument(listOf(textPage("Hello world")))).export(
            input,
            "Report",
            OfficeFormat.HTML,
            PageRange.All,
            "2026-10-17T10:00:00Z",
            ByteArrayOutputStream(),
        )
        assertThat(rasterizer.renders).isEqualTo(0)
    }

    @Test
    fun a_pdf_that_cannot_be_opened_for_pages_is_an_unreadable_file() = runTest {
        val failure = runCatching {
            converter(FakeRasterizer(0), FakePdfDocument(emptyList())).export(
                input,
                "Report",
                OfficeFormat.DOCX,
                PageRange.All,
                "2026-10-17T10:00:00Z",
                ByteArrayOutputStream(),
            )
        }.exceptionOrNull()
        assertThat((failure as ConversionException).failure).isEqualTo(ConversionFailure.UNREADABLE_FILE)
    }

    @Test
    fun a_password_protected_pdf_is_a_PASSWORD_PROTECTED_failure_not_an_unreadable_one() = runTest {
        val failure = runCatching {
            converter(FakeRasterizer(0, PdfOpenFailure.PASSWORD_REQUIRED), FakePdfDocument(emptyList())).export(
                input,
                "Report",
                OfficeFormat.DOCX,
                PageRange.All,
                "2026-10-17T10:00:00Z",
                ByteArrayOutputStream(),
            )
        }.exceptionOrNull()
        assertThat((failure as ConversionException).failure).isEqualTo(ConversionFailure.PASSWORD_PROTECTED)
    }

    @Test
    fun a_wrong_password_is_also_PASSWORD_PROTECTED_and_a_pdf_with_no_pages_says_so() = runTest {
        val wrong = runCatching {
            converter(FakeRasterizer(0, PdfOpenFailure.WRONG_PASSWORD), FakePdfDocument(emptyList())).export(
                input, "Report", OfficeFormat.DOCX, PageRange.All, "2026-10-17T10:00:00Z", ByteArrayOutputStream(),
            )
        }.exceptionOrNull()
        assertThat((wrong as ConversionException).failure).isEqualTo(ConversionFailure.PASSWORD_PROTECTED)

        val empty = runCatching {
            converter(FakeRasterizer(0, PdfOpenFailure.NO_PAGES), FakePdfDocument(emptyList())).export(
                input, "Report", OfficeFormat.DOCX, PageRange.All, "2026-10-17T10:00:00Z", ByteArrayOutputStream(),
            )
        }.exceptionOrNull()
        assertThat((empty as ConversionException).failure).isEqualTo(ConversionFailure.NO_PAGES)
    }

    @Test
    fun a_page_past_the_end_is_clamped_into_the_document_and_still_converts() = runTest {
        val output = ByteArrayOutputStream()
        converter(FakeRasterizer(2), FakePdfDocument(listOf(textPage("a"), textPage("Last page")))).export(
            input,
            "Report",
            OfficeFormat.JSON,
            PageRange.Single(9),
            "2026-10-17T10:00:00Z",
            output,
        )
        val text = String(output.toByteArray(), Charsets.UTF_8)
        assertThat(text).contains("\"pageCount\": 1")
        assertThat(text).contains("Last page")
    }

    /** A stream that remembers whether it was closed, as the document provider's stream must be once a save ends. */
    private class ClosingStream : ByteArrayOutputStream() {
        var closed = false

        override fun close() {
            closed = true
        }
    }

    @Test
    fun a_refused_export_still_closes_the_stream_the_destination_opened() = runTest {
        val output = ClosingStream()
        runCatching {
            converter(FakeRasterizer(0), FakePdfDocument(emptyList())).export(
                input,
                "Report",
                OfficeFormat.DOCX,
                PageRange.All,
                "2026-10-17T10:00:00Z",
                output,
            )
        }
        assertThat(output.closed).isTrue()
    }

    @Test
    fun progress_is_told_as_each_page_of_text_is_read() = runTest {
        val seen = mutableListOf<Pair<Int, Int>>()
        converter(FakeRasterizer(2), FakePdfDocument(listOf(textPage("First page"), textPage("Second page")))).export(
            input,
            "Report",
            OfficeFormat.JSON,
            PageRange.All,
            "2026-10-17T10:00:00Z",
            ByteArrayOutputStream(),
        ) { done, total -> seen += done to total }
        assertThat(seen).containsExactly(1 to 2, 2 to 2).inOrder()
    }

    @Test
    fun a_pdf_with_no_text_layer_is_refused_and_says_so() = runTest {
        val output = ByteArrayOutputStream()
        val failure = runCatching {
            converter(FakeRasterizer(2), FakePdfDocument(listOf(PdfPageText.EMPTY, PdfPageText.EMPTY))).export(
                input,
                "Scan",
                OfficeFormat.DOCX,
                PageRange.All,
                "2026-10-17T10:00:00Z",
                output,
            )
        }.exceptionOrNull()
        assertThat((failure as ConversionException).failure).isEqualTo(ConversionFailure.NO_TEXT)
        assertThat(output.size()).isEqualTo(0)
    }

    @Test
    fun a_scanned_page_is_read_with_the_recogniser_and_its_words_are_written() = runTest {
        val recogniser = ScriptedRecognizer(listOf("Hello", "scan"))
        val output = ByteArrayOutputStream()

        converter(FakeRasterizer(1), FakePdfDocument(listOf(PdfPageText.EMPTY)), RecognizerRegistry(listOf(recogniser))).export(
            input,
            "Scan",
            OfficeFormat.HTML,
            PageRange.All,
            "2026-10-17T10:00:00Z",
            output,
        )

        assertThat(recogniser.calls).isEqualTo(1)
        assertThat(output.toString(Charsets.UTF_8.name())).contains("Hello scan")
    }

    @Test
    fun a_reviewed_reading_is_written_as_checked_without_reading_the_scan_again() = runTest {
        val recogniser = ScriptedRecognizer(listOf("First"))
        val converter = converter(FakeRasterizer(1), FakePdfDocument(listOf(PdfPageText.EMPTY)), RecognizerRegistry(listOf(recogniser)))

        val reading = converter.recognise(input, PageRange.All)
        val page = checkNotNull(reading.page(0))
        assertThat(page.text).isEqualTo("First")
        val output = ByteArrayOutputStream()
        converter.export(
            input,
            "Scan",
            OfficeFormat.HTML,
            PageRange.All,
            "2026-10-17T10:00:00Z",
            output,
            scan = reading.withPage(page.edited("Corrected line")),
        )

        assertThat(recogniser.calls).isEqualTo(1)
        assertThat(output.toString(Charsets.UTF_8.name())).contains("Corrected line")
    }

    @Test
    fun a_scan_the_recogniser_cannot_read_is_a_recognition_failure_not_an_empty_document() = runTest {
        val output = ByteArrayOutputStream()
        val failure = runCatching {
            converter(
                FakeRasterizer(1),
                FakePdfDocument(listOf(PdfPageText.EMPTY)),
                RecognizerRegistry(listOf(FailingRecognizer())),
            ).export(
                input,
                "Scan",
                OfficeFormat.DOCX,
                PageRange.All,
                "2026-10-17T10:00:00Z",
                output,
            )
        }.exceptionOrNull()
        assertThat((failure as ConversionException).failure).isEqualTo(ConversionFailure.RECOGNITION_FAILED)
        assertThat(output.size()).isEqualTo(0)
    }

    /** A page of a scan with a stamp: its picture covers the page, and its own text layer is the stamp [words] alone. */
    private fun stampedPage(words: String): PdfPageText {
        val stamp = textPage(words)
        return PdfPageText(stamp.codePoints, stamp.boxes, listOf(PdfRect(0f, 0f, 595f, 842f)))
    }

    @Test
    fun a_stamped_scan_keeps_its_stamp_and_reads_the_rest_of_the_page_with_the_recogniser() = runTest {
        val recogniser = ScriptedRecognizer(listOf("Hello", "scan"))
        val output = ByteArrayOutputStream()

        converter(FakeRasterizer(1), FakePdfDocument(listOf(stampedPage("BATES 000123"))), RecognizerRegistry(listOf(recogniser)))
            .export(input, "Scan", OfficeFormat.HTML, PageRange.All, "2026-10-17T10:00:00Z", output)

        assertThat(recogniser.calls).isEqualTo(1)
        val html = output.toString(Charsets.UTF_8.name())
        assertThat(html).contains("BATES 000123")
        assertThat(html).contains("Hello scan")
    }

    @Test
    fun a_born_digital_page_with_a_picture_behind_its_text_is_not_read_again() = runTest {
        val recogniser = ScriptedRecognizer(listOf("Garbage"))
        // Long text across the page: its boxes cover far more than the stamp share, so the page is not a stamped scan.
        val body = textPage("lorem ipsum dolor sit amet ".repeat(60))
        val page = PdfPageText(body.codePoints, body.boxes, listOf(PdfRect(0f, 0f, 595f, 842f)))
        val output = ByteArrayOutputStream()

        converter(FakeRasterizer(1), FakePdfDocument(listOf(page)), RecognizerRegistry(listOf(recogniser)))
            .export(input, "Report", OfficeFormat.HTML, PageRange.All, "2026-10-17T10:00:00Z", output)

        assertThat(recogniser.calls).isEqualTo(0)
        assertThat(output.toString(Charsets.UTF_8.name())).doesNotContain("Garbage")
    }

    @Test
    fun a_stamp_is_told_from_a_page_of_text_by_its_picture_and_by_how_much_text_it_has() {
        val stamp = stampedPage("BATES 000123")
        val size = PdfSize(595f, 842f)

        assertThat(isStampedScan(stamp, size)).isTrue()
        assertThat(isStampedScan(textPage("BATES 000123"), size)).isFalse()
        val smallPicture = PdfPageText(stamp.codePoints, stamp.boxes, listOf(PdfRect(0f, 0f, 100f, 100f)))
        assertThat(isStampedScan(smallPicture, size)).isFalse()
        val body = textPage("lorem ipsum dolor sit amet ".repeat(60))
        assertThat(isStampedScan(PdfPageText(body.codePoints, body.boxes, stamp.images), size)).isFalse()
    }

    @Test
    fun a_recognised_line_on_a_stamp_is_not_written_twice() {
        val stamp = LayoutLine("BATES 000123", 0.07f, 0.07f, 0.17f, 0.085f)
        val recognised = listOf(LayoutLine("BATES 000123", 0.07f, 0.07f, 0.17f, 0.085f), LayoutLine("Hello scan", 0.1f, 0.1f, 0.25f, 0.15f))

        val merged = mergeStamped(listOf(stamp), recognised)

        assertThat(merged.map { it.text }).containsExactly("BATES 000123", "Hello scan").inOrder()
    }

    /** A recogniser that reads [words] on one line of every page it is given, and counts the pages it reads. */
    private class ScriptedRecognizer(private val words: List<String>) : TextRecognizer {
        var calls = 0
        override val engine = "scripted"
        override val engineVersion = "1"
        override val isAvailable = true
        override val supportedLanguages = setOf("en")

        override suspend fun recognize(request: OcrRequest): OcrOutcome {
            calls++
            val line = OcrLine(
                words.mapIndexed { index, word ->
                    val left = 0.1f + index * 0.2f
                    OcrWord(
                        text = word,
                        corners = listOf(Point(left, 0.1f), Point(left + 0.15f, 0.1f), Point(left + 0.15f, 0.15f), Point(left, 0.15f)),
                        confidence = 0.95f,
                    )
                },
            )
            return OcrOutcome.Recognised(OcrPageResult(request.pageId, listOf(line), "en", engine, engineVersion))
        }
    }

    /** A recogniser that cannot read the page it is given. */
    private class FailingRecognizer : TextRecognizer {
        override val engine = "failing"
        override val engineVersion = "1"
        override val isAvailable = true
        override val supportedLanguages = setOf("en")

        override suspend fun recognize(request: OcrRequest): OcrOutcome = OcrOutcome.Failed("broken")
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.core.domain.export.PageRange
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.office.OfficeFormat
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.RasterizedPage
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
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

    private class FakeRasterizer(private val count: Int) : DocumentRasterizer {
        var renders = 0

        override suspend fun pageCount(file: File): Int = count

        override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? {
            renders++
            return RasterizedPage(byteArrayOf(1, 2, 3), 10, 10)
        }
    }

    private fun converter(rasterizer: DocumentRasterizer, document: FakePdfDocument) = PdfToOffice(
        rasterizer = rasterizer,
        pdfEngine = FakeEngine(document),
        builder = OfficeDocumentBuilder(FigureCropper { _, _ -> null }),
        dispatchers = dispatchers,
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
        val text = output.toString(Charsets.UTF_8)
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
        val text = output.toString(Charsets.UTF_8)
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
    fun a_pdf_that_cannot_be_opened_for_pages_has_no_pages_to_convert() = runTest {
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
        assertThat((failure as ConversionException).failure).isEqualTo(ConversionFailure.NO_PAGES)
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
        val text = output.toString(Charsets.UTF_8)
        assertThat(text).contains("\"pageCount\": 1")
        assertThat(text).contains("Last page")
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
}

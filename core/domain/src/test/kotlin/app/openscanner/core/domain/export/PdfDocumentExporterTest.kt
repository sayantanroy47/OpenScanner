// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.Point
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.PdfWriteResult
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import app.openscanner.engine.imaging.RedactRegion
import kotlin.time.Instant

/** What the PDF export hands the engine: the pages as the spec made them, and the text layer when asked for (M1 1.11-05). */
class PdfDocumentExporterTest {
    @get:Rule
    val temp = TemporaryFolder()

    private class RecordingPdf : PdfExporter {
        override val engineVersion = "recording"
        var pages: List<PdfPageImage> = emptyList()
        var text: List<List<PdfWord>>? = null
        var wrote = false

        override suspend fun write(
            destination: String,
            title: String,
            pages: Sequence<PdfPageImage>,
            textFor: ((index: Int) -> List<PdfWord>)?,
            attachments: List<app.openscanner.engine.pdf.PdfAttachment>,
        ): PdfWriteResult {
            wrote = true
            this.pages = pages.toList()
            this.text = textFor?.let { text -> this.pages.indices.map(text) }
            return PdfWriteResult.Written(destination, 1)
        }
    }

    private val document = Document(
        id = DocumentId("d1"),
        title = "Receipt",
        createdAt = Instant.fromEpochMilliseconds(0),
        updatedAt = Instant.fromEpochMilliseconds(0),
    )

    private fun page(index: Int) = ExportPage(index, ByteArray(4) { 1 }, 1000, 2000)

    private fun recognised(vararg words: String): OcrPageResult {
        val corners = listOf(Point(0.1f, 0.1f), Point(0.3f, 0.1f), Point(0.3f, 0.12f), Point(0.1f, 0.12f))
        return OcrPageResult("p", listOf(OcrLine(words.map { OcrWord(it, corners, 0.95f) })), "en", "test", "1")
    }

    private fun exporter(pdf: PdfExporter, results: Map<Int, OcrPageResult> = emptyMap()) =
        PdfDocumentExporter(
            pdf,
            TestDispatchers(eager = true),
            textOf = { _, index -> results[index] },
            // Fixed, so the test does not depend on the region the machine running it is set to.
            regionPaper = { PaperPreset.A4 },
        )

    @Test
    fun the_recorded_text_of_each_page_becomes_its_text_layer() = runTest {
        val pdf = RecordingPdf()

        exporter(pdf, mapOf(0 to recognised("Total", "42"))).export(
            document,
            listOf(page(0), page(1)),
            ExportSpec(ExportFormat.PDF),
            temp.newFolder().resolve("a.pdf").path,
        )

        val layers = pdf.text!!
        assertThat(layers[0].map { it.text }).containsExactly("Total", "42").inOrder()
        // A page with no recorded text still has a layer, an empty one: the structure does not depend on OCR having run.
        assertThat(layers[1]).isEmpty()
    }

    @Test
    fun with_the_switch_off_the_engine_is_given_no_text_at_all() = runTest {
        val pdf = RecordingPdf()

        exporter(pdf, mapOf(0 to recognised("Total"))).export(
            document,
            listOf(page(0)),
            ExportSpec(ExportFormat.PDF, includeTextLayer = false),
            temp.newFolder().resolve("a.pdf").path,
        )

        assertThat(pdf.wrote).isTrue()
        assertThat(pdf.text).isNull()
    }

    @Test
    fun a_bilevel_page_reaches_the_engine_as_bilevel_and_keeps_the_sheet_size_of_its_render() = runTest {
        val pdf = RecordingPdf()
        val bits = ByteArray(2 * 4) { 0xFF.toByte() }
        // Scaled down to 16 x 4 for the size cap, from a render that was 1600 x 400.
        val small = ExportPage(0, ByteArray(0), 16, 4, bilevel = bits, sheetWidthPx = 1600, sheetHeightPx = 400)

        val spec = ExportSpec(ExportFormat.PDF, oneBit = true)
        exporter(pdf).export(document, listOf(small), spec, temp.newFolder().resolve("b.pdf").path)

        val sent = pdf.pages.single() as PdfPageImage.Bilevel
        assertThat(sent.widthPx).isEqualTo(16)
        // The page has the shape of the render's 1600 x 400 px, fitted to A4's long side (A4-D1), not of the 16 px it was shrunk to.
        assertThat(sent.widthPt).isWithin(0.01f).of(297f / 25.4f * 72f)
        assertThat(sent.heightPt).isWithin(0.01f).of(297f / 25.4f * 72f / 4f)
    }

    @Test
    fun a_jpeg_page_reaches_the_engine_unchanged() = runTest {
        val pdf = RecordingPdf()

        val destination = temp.newFolder().resolve("c.pdf").path
        exporter(pdf).export(document, listOf(page(0)), ExportSpec(ExportFormat.PDF), destination)

        val sent = pdf.pages.single() as PdfPageImage.Jpeg
        assertThat(sent.bytes.toList()).isEqualTo(listOf<Byte>(1, 1, 1, 1))
    }

    @Test
    fun a_word_under_a_mask_is_left_out_of_the_text_layer() = runTest {
        val pdf = RecordingPdf()
        // The recognised words sit at 10-30 % across and 10-12 % down; the mask covers them on page 0 only.
        val spec = ExportSpec(
            ExportFormat.PDF,
            masks = listOf(PageMask(0, listOf(RedactRegion(0.05f, 0.05f, 0.5f, 0.2f)))),
        )

        exporter(pdf, mapOf(0 to recognised("IBAN", "DE89"), 1 to recognised("Total"))).export(
            document,
            listOf(page(0), page(1)),
            spec,
            temp.newFolder().resolve("m.pdf").path,
        )

        assertThat(pdf.text!![0]).isEmpty()
        assertThat(pdf.text!![1].map { it.text }).containsExactly("Total")
    }
}

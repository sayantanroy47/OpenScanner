// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.core.model.Point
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
import app.openscanner.engine.pdf.viewer.PdfLink
import app.openscanner.engine.pdf.viewer.PdfOutlineItem
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File

/** The OCR fallback for garbled pages (M3 5.2, FR-OCR-008): when it answers, what it answers with, and what the document keeps. */
class GarbledPageFallbackTest {
    private val file = File("doc.pdf")
    private val size = PdfSize(600f, 800f)
    private val usable = pageText("Readable text on this page.")
    private val garbled = pageText("�".repeat(12))

    private fun pageText(text: String): PdfPageText {
        val codes = text.codePoints().toArray()
        val boxes = FloatArray(codes.size * 4) { i ->
            when (i % 4) {
                0 -> 10f + (i / 4) * 5f
                1 -> 100f
                2 -> 15f + (i / 4) * 5f
                else -> 112f
            }
        }
        return PdfPageText(codes, boxes)
    }

    private class CountingRasterizer : DocumentRasterizer {
        var renders = 0
        override suspend fun pageCount(file: File): Int = 1
        override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage {
            renders++
            return RasterizedPage(jpeg = ByteArray(4), widthPx = 100, heightPx = 100)
        }
    }

    private class ReadingRecognizer : TextRecognizer {
        override val engine: String = "fake"
        override val engineVersion: String = "1"
        override val isAvailable: Boolean = true
        override val supportedLanguages: Set<String> = setOf("en")
        var reads = 0
        override suspend fun recognize(request: OcrRequest): OcrOutcome {
            reads++
            val box = listOf(Point(0.1f, 0.1f), Point(0.3f, 0.1f), Point(0.3f, 0.12f), Point(0.1f, 0.12f))
            return OcrOutcome.Recognised(
                OcrPageResult(
                    pageId = request.pageId,
                    lines = listOf(OcrLine(listOf(OcrWord("Recognised", box, 0.9f)))),
                    languageTag = "en",
                    engine = engine,
                    engineVersion = engineVersion,
                ),
            )
        }
    }

    private class FakeDocument(private val text: PdfPageText) : PdfDocument {
        override val pageCount: Int = 1
        override suspend fun pageSize(index: Int) = PdfSize(600f, 800f)
        override suspend fun pageLabel(index: Int) = "1"
        override suspend fun outline(): List<PdfOutlineItem> = emptyList()
        override suspend fun links(index: Int): List<PdfLink> = emptyList()
        override suspend fun renderTile(request: TileRequest): RenderedTile? = null
        override suspend fun pageText(index: Int): PdfPageText = text
        override suspend fun close() = Unit
    }

    @Test
    fun a_page_with_usable_text_is_never_read_again() = runTest {
        val rasterizer = CountingRasterizer()
        val fallback = GarbledPageFallback(TestDispatchers(eager = true), rasterizer, RecognizerRegistry(listOf(ReadingRecognizer())))

        val replacement = fallback.replacement(file, 0, usable, size)

        assertThat(replacement).isNull()
        assertThat(rasterizer.renders).isEqualTo(0)
    }

    @Test
    fun a_garbled_page_with_no_recogniser_keeps_its_own_text() = runTest {
        val fallback = GarbledPageFallback(TestDispatchers(eager = true), CountingRasterizer(), RecognizerRegistry(emptyList()))

        assertThat(fallback.replacement(file, 0, garbled, size)).isNull()
    }

    @Test
    fun a_garbled_page_reads_its_ocr_text_once_and_then_serves_it_from_the_cache() = runTest {
        val rasterizer = CountingRasterizer()
        val recognizer = ReadingRecognizer()
        val fallback = GarbledPageFallback(TestDispatchers(eager = true), rasterizer, RecognizerRegistry(listOf(recognizer)))

        val first = fallback.replacement(file, 0, garbled, size)
        val second = fallback.replacement(file, 0, garbled, size)

        assertThat(first).isNotNull()
        assertThat(first!!.codePoints.size).isGreaterThan(0)
        assertThat(second).isSameInstanceAs(first)
        assertThat(rasterizer.renders).isEqualTo(1)
        assertThat(recognizer.reads).isEqualTo(1)
    }

    @Test
    fun a_file_saved_in_place_is_read_again_rather_than_served_from_the_old_reading() = runTest {
        val real = File.createTempFile("garbled", ".pdf")
        try {
            real.writeBytes(ByteArray(10))
            val rasterizer = CountingRasterizer()
            val fallback = GarbledPageFallback(TestDispatchers(eager = true), rasterizer, RecognizerRegistry(listOf(ReadingRecognizer())))
            fallback.replacement(real, 0, garbled, size)

            real.writeBytes(ByteArray(20))
            fallback.replacement(real, 0, garbled, size)

            assertThat(rasterizer.renders).isEqualTo(2)
        } finally {
            real.delete()
        }
    }

    @Test
    fun the_document_reports_a_replaced_page_and_keeps_its_pictures() = runTest {
        val picture = PdfRect(left = 0f, top = 0f, right = 50f, bottom = 50f)
        val original = PdfPageText(garbled.codePoints, garbled.boxes, images = listOf(picture))
        val replaced = mutableListOf<Int>()
        val fallback =
            GarbledPageFallback(TestDispatchers(eager = true), CountingRasterizer(), RecognizerRegistry(listOf(ReadingRecognizer())))
        val document = FallbackPdfDocument(FakeDocument(original), file, fallback) { replaced += it }

        val text = document.pageText(0)

        assertThat(replaced).containsExactly(0)
        assertThat(text.images).containsExactly(picture)
        assertThat(text.size).isGreaterThan(0)
    }

    @Test
    fun a_usable_page_through_the_document_is_passed_through_unchanged() = runTest {
        val fallback =
            GarbledPageFallback(TestDispatchers(eager = true), CountingRasterizer(), RecognizerRegistry(listOf(ReadingRecognizer())))
        val replaced = mutableListOf<Int>()
        val document = FallbackPdfDocument(FakeDocument(usable), file, fallback) { replaced += it }

        assertThat(document.pageText(0)).isSameInstanceAs(usable)
        assertThat(replaced).isEmpty()
    }
}

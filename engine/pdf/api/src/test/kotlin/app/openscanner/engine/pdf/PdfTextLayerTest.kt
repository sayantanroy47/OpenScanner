// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

import app.openscanner.core.model.Point
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The PDF text layer (FR-OCR-004).
 *
 * It lives here, beside the layer it tests, because the conversion belongs to the PDF engine: the
 * writer consumes OCR text, not the other way round. It moved out of `OcrDocumentCodecTest` when
 * `checkModuleGraph` (1.1-07) rejected the OCR contract depending on the PDF engine.
 */
class PdfTextLayerTest {
    private fun word(
        text: String,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        confidence: Float = 0.9f,
        blockIndex: Int = 0,
    ) = OcrWord(
        text = text,
        corners = listOf(
            Point(left, top),
            Point(right, top),
            Point(right, bottom),
            Point(left, bottom),
        ),
        confidence = confidence,
        blockIndex = blockIndex,
    )

    private fun page(words: List<OcrWord>, blockIndex: Int = 0) = OcrPageResult(
        pageId = "p1",
        lines = listOf(OcrLine(words = words, blockIndex = blockIndex)),
        languageTag = "en",
        engine = "test",
        engineVersion = "1",
    )

    @Test
    fun `words become a layer in reading order`() {
        val result = page(
            listOf(
                word("Invoice", 0.1f, 0.1f, 0.3f, 0.13f),
                word("total", 0.35f, 0.1f, 0.5f, 0.13f),
            ),
        )

        val layer = PdfTextLayer.of(result)

        assertThat(layer.map { it.text }).containsExactly("Invoice", "total").inOrder()
    }

    @Test
    fun `a page with no text produces an empty layer rather than a null`() {
        assertThat(PdfTextLayer.of(OcrPageResult.empty("p1", "en", "t", "1"))).isEmpty()
    }

    @Test
    fun `low-confidence words are dropped from the layer`() {
        val result = page(
            listOf(
                word("certain", 0.1f, 0.1f, 0.3f, 0.13f, confidence = 0.95f),
                word("guess", 0.35f, 0.1f, 0.5f, 0.13f, confidence = 0.08f),
            ),
        )

        val layer = PdfTextLayer.of(result)

        // Nonsense in a search index is worse than a missing word: it makes a document match a query it
        // has nothing to do with.
        assertThat(layer.map { it.text }).containsExactly("certain")
    }

    @Test
    fun `a word without ascenders still gets a font size that covers it`() {
        // "sun" measured tightly around x-height: a short box.
        val result = page(listOf(word("sun", 0.1f, 0.50f, 0.2f, 0.52f)))

        val layer = PdfTextLayer.of(result)

        val placed = layer.single()
        val originalHeight = 0.02f
        // The box is grown, never shrunk: an oversized invisible glyph still selects, an undersized one
        // leaves a gap in the extracted text.
        assertThat(placed.bottom - placed.top).isGreaterThan(originalHeight)
    }

    @Test
    fun `a word at the top of the page does not extend above it`() {
        val result = page(listOf(word("Title", 0.1f, 0.0f, 0.3f, 0.02f)))

        val layer = PdfTextLayer.of(result)

        assertThat(layer.single().top).isAtLeast(0f)
    }

    @Test
    fun `a word at the bottom of the page does not extend below it`() {
        val result = page(listOf(word("end", 0.1f, 0.98f, 0.2f, 1.0f)))

        val layer = PdfTextLayer.of(result)

        assertThat(layer.single().bottom).isAtMost(1f)
    }

    @Test
    fun `every placed word reports an overlap of at least 0_8`() {
        // FR-OCR-004's acceptance criterion, measured on the layer the writer will actually draw.
        val result = page(
            listOf(
                word("Invoice", 0.10f, 0.10f, 0.30f, 0.135f),
                word("total", 0.35f, 0.10f, 0.47f, 0.135f),
                word("sun", 0.10f, 0.20f, 0.18f, 0.218f),
                word("1,234.56", 0.20f, 0.20f, 0.42f, 0.218f),
            ),
        )

        PdfTextLayer.of(result).forEach { placed ->
            val source = result.words.first { it.text == placed.text }
            assertThat(PdfTextLayer.overlapOf(placed, source)).isAtLeast(0.8f)
        }
    }

    @Test
    fun `the overlap is a true intersection over union against the source box`() {
        val source = word("box", 0.2f, 0.2f, 0.4f, 0.3f)
        val exact = PdfWord("box", 0.2f, 0.2f, 0.4f, 0.3f, 1f)
        val half = PdfWord("box", 0.2f, 0.2f, 0.4f, 0.25f, 1f)
        val elsewhere = PdfWord("box", 0.6f, 0.6f, 0.8f, 0.7f, 1f)

        assertThat(PdfTextLayer.overlapOf(exact, source)).isWithin(1e-4f).of(1f)
        assertThat(PdfTextLayer.overlapOf(half, source)).isWithin(1e-4f).of(0.5f)
        assertThat(PdfTextLayer.overlapOf(elsewhere, source)).isEqualTo(0f)
    }

    @Test
    fun `blank words are not placed`() {
        val result = page(
            listOf(
                word("real", 0.1f, 0.1f, 0.2f, 0.13f),
                word("   ", 0.3f, 0.1f, 0.4f, 0.13f),
            ),
        )

        assertThat(PdfTextLayer.of(result).map { it.text }).containsExactly("real")
    }

    @Test
    fun `blocks are placed in order, not interleaved`() {
        val result = OcrPageResult(
            pageId = "p1",
            lines = listOf(
                OcrLine(listOf(word("second", 0.1f, 0.1f, 0.3f, 0.13f, blockIndex = 1)), blockIndex = 1),
                OcrLine(listOf(word("first", 0.1f, 0.5f, 0.3f, 0.53f, blockIndex = 0)), blockIndex = 0),
            ),
            languageTag = "en",
            engine = "t",
            engineVersion = "1",
        )

        val layer = PdfTextLayer.of(result)

        assertThat(layer.map { it.text }).containsExactly("first", "second").inOrder()
    }

    @Test
    fun `a document layer has one entry per page, empty ones included`() {
        val pages = listOf(
            page(listOf(word("one", 0.1f, 0.1f, 0.2f, 0.13f))),
            null,
            OcrPageResult.empty("p3", "en", "t", "1"),
        )

        val layers = PdfTextLayer.ofDocument(pages)

        // The writer needs a per-page answer: "this page has no text" is a different statement from
        // "this export carries no text layer at all".
        assertThat(layers).hasSize(3)
        assertThat(layers[0]).hasSize(1)
        assertThat(layers[1]).isEmpty()
        assertThat(layers[2]).isEmpty()
    }

    @Test
    fun `unusable words are counted for the diagnostics screen`() {
        val result = page(
            listOf(
                word("good", 0.1f, 0.1f, 0.2f, 0.13f),
                word("flat", 0.3f, 0.1f, 0.3f, 0.1f),
            ),
        )

        assertThat(PdfTextLayer.unusableWords(result)).isEqualTo(1)
    }

    @Test
    fun `a very short word is still placed`() {
        val result = page(listOf(word("a", 0.5f, 0.5f, 0.52f, 0.52f)))

        val layer = PdfTextLayer.of(result)

        assertThat(layer).hasSize(1)
        assertThat(layer.single().right).isGreaterThan(layer.single().left)
    }

    /** A word whose text runs down the page: its corners in the text's own order start at the box's top-right. */
    private fun downward(text: String, left: Float, top: Float, right: Float, bottom: Float) = OcrWord(
        text = text,
        corners = listOf(Point(right, top), Point(right, bottom), Point(left, bottom), Point(left, top)),
        confidence = 0.9f,
    )

    /** A word whose text runs up the page: it starts at the box's bottom-left. */
    private fun upward(text: String, left: Float, top: Float, right: Float, bottom: Float) = OcrWord(
        text = text,
        corners = listOf(Point(left, bottom), Point(left, top), Point(right, top), Point(right, bottom)),
        confidence = 0.9f,
    )

    @Test
    fun `a word whose text runs down the page is written along it and padded across it`() {
        val layer = PdfTextLayer.of(page(listOf(downward("Total", 0.8f, 0.2f, 0.83f, 0.5f))))

        val word = layer.single()
        assertThat(word.rotation).isEqualTo(90)
        // Its length along the text is the box's own; the padding goes across the text, on the left and the right.
        assertThat(word.top).isWithin(1e-6f).of(0.2f)
        assertThat(word.bottom).isWithin(1e-6f).of(0.5f)
        assertThat(word.left).isLessThan(0.8f)
        assertThat(word.right).isGreaterThan(0.83f)
        assertThat(PdfTextLayer.overlapOf(word, downward("Total", 0.8f, 0.2f, 0.83f, 0.5f))).isAtLeast(0.8f)
    }

    @Test
    fun `a word whose text runs up the page is turned the other way`() {
        val layer = PdfTextLayer.of(page(listOf(upward("Total", 0.05f, 0.4f, 0.08f, 0.7f))))

        assertThat(layer.single().rotation).isEqualTo(270)
    }

    @Test
    fun `a short upright word in a box taller than wide stays upright`() {
        // A lone "2" in a table cell: the box is taller than wide, but the text runs left to right.
        val layer = PdfTextLayer.of(page(listOf(word("2", 0.5f, 0.5f, 0.51f, 0.53f))))

        assertThat(layer.single().rotation).isEqualTo(0)
    }

    @Test
    fun `the words of a downward line are written top to bottom`() {
        val line = listOf(downward("second", 0.8f, 0.5f, 0.83f, 0.7f), downward("first", 0.8f, 0.2f, 0.83f, 0.45f))

        val layer = PdfTextLayer.of(page(line))

        assertThat(layer.map { it.text }).containsExactly("first", "second").inOrder()
    }

    @Test
    fun `a word written without a rotation is still upright for older callers`() {
        assertThat(PdfWord("a", 0f, 0f, 1f, 1f).rotation).isEqualTo(0)
    }
}

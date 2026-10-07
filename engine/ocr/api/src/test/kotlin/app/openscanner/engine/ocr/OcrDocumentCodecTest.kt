package app.openscanner.engine.ocr

import app.openscanner.core.model.Point
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The `ocr.json` format and the PDF text layer (FR-OCR-002, FR-OCR-004).
 *
 * The round-trip test is the one that matters most. A recipe and an OCR record share a requirement: a
 * document written by a newer build must still open, and its text must not be silently lost. That is
 * what the version field and the unknown-field preservation exist for, and it is cheap to check.
 */
class OcrDocumentCodecTest {

    private fun word(
        text: String,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        confidence: Float = 0.95f,
        lineIndex: Int = 0,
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
        lineIndex = lineIndex,
        blockIndex = blockIndex,
    )

    private fun result(
        lines: List<OcrLine> = listOf(
            OcrLine(
                words = listOf(
                    word("Invoice", 0.1f, 0.1f, 0.3f, 0.13f),
                    word("total", 0.35f, 0.1f, 0.5f, 0.13f),
                ),
                blockIndex = 0,
            ),
        ),
        userEdited: Boolean = false,
    ) = OcrPageResult(
        pageId = "p1",
        lines = lines,
        languageTag = "en",
        engine = "test-engine",
        engineVersion = "1",
        userEdited = userEdited,
    )

    @Test
    fun `a result survives a round trip exactly`() {
        val original = result()

        val decoded = OcrDocumentCodec.decode(OcrDocumentCodec.encode(original))

        assertThat(decoded).isNotNull()
        assertThat(decoded!!.pageId).isEqualTo(original.pageId)
        assertThat(decoded.languageTag).isEqualTo(original.languageTag)
        assertThat(decoded.engine).isEqualTo(original.engine)
        assertThat(decoded.engineVersion).isEqualTo(original.engineVersion)
        assertThat(decoded.userEdited).isEqualTo(original.userEdited)
        assertThat(decoded.text).isEqualTo(original.text)
        assertThat(decoded.words.map { it.text }).containsExactly("Invoice", "total").inOrder()
        // The boxes have to survive too: they are what places the PDF's text layer.
        assertThat(decoded.words.first().corners.first().x).isWithin(1e-6f).of(0.1f)
        assertThat(decoded.words.first().bounds[3]).isWithin(1e-6f).of(0.13f)
    }

    @Test
    fun `the user-edited flag survives, which is what stops OCR overwriting a correction`() {
        val edited = result(userEdited = true)

        val decoded = OcrDocumentCodec.decode(OcrDocumentCodec.encode(edited))

        assertThat(decoded!!.userEdited).isTrue()
    }

    @Test
    fun `an empty result round-trips as empty rather than as a failure`() {
        val empty = OcrPageResult.empty("p9", "en", "test", "1")

        val decoded = OcrDocumentCodec.decode(OcrDocumentCodec.encode(empty))

        // A photograph of a landscape has no text, and that is not an error.
        assertThat(decoded).isNotNull()
        assertThat(decoded!!.isEmpty).isTrue()
        assertThat(decoded.text).isEmpty()
    }

    @Test
    fun `a corrupt file decodes to null rather than throwing`() {
        // Refusing to open the *document* because one page's text is damaged would be a worse outcome
        // than "this page's text is unavailable".
        assertThat(OcrDocumentCodec.decode("not json at all")).isNull()
        assertThat(OcrDocumentCodec.decode("")).isNull()
        assertThat(OcrDocumentCodec.decode("""{"version":1}""")).isNull()
    }

    @Test
    fun `a file from a newer version is decodable and recognised as newer`() {
        // A future build's record: it has the fields this one knows plus one it does not.
        val future = """
            {
              "version": 99,
              "pageId": "p1",
              "languageTag": "de",
              "engine": "paddle",
              "engineVersion": "9",
              "lines": [],
              "somethingNew": {"nested": true}
            }
        """.trimIndent()

        val attempt = OcrDocumentCodec.decodeOrNull(future)
        val decoded = attempt.getOrNull()

        // A newer build's record has fields this one has never heard of, and it must still decode:
        // ARD 7.3's rule is that a newer version's document opens, not that it opens perfectly.
        assertThat(attempt.exceptionOrNull()?.message).isNull()
        assertThat(decoded).isNotNull()
        assertThat(decoded!!.languageTag).isEqualTo("de")
        assertThat(OcrDocumentCodec.isCurrentVersion(future)).isFalse()
    }

    @Test
    fun `the version is written, so a reader can tell what wrote it`() {
        val encoded = OcrDocumentCodec.encode(result())

        assertThat(encoded).contains("\"version\":${OcrDocument.CURRENT_VERSION}")
        assertThat(OcrDocumentCodec.isCurrentVersion(encoded)).isTrue()
    }

    @Test
    fun `reading order is blocks then lines, not insertion order`() {
        // Two columns: the second block's lines come after the first block's, whatever order they were
        // recognised in.
        val twoColumns = result(
            lines = listOf(
                OcrLine(listOf(word("right", 0.6f, 0.1f, 0.8f, 0.13f, blockIndex = 1)), blockIndex = 1),
                OcrLine(listOf(word("left", 0.1f, 0.1f, 0.3f, 0.13f, blockIndex = 0)), blockIndex = 0),
            ),
        )

        val text = OcrText.of(twoColumns)

        assertThat(text.indexOf("left")).isLessThan(text.indexOf("right"))
    }

    @Test
    fun `blocks are separated by a blank line`() {
        val twoBlocks = result(
            lines = listOf(
                OcrLine(listOf(word("first", 0.1f, 0.1f, 0.3f, 0.13f)), blockIndex = 0),
                OcrLine(listOf(word("second", 0.1f, 0.2f, 0.4f, 0.23f)), blockIndex = 1),
            ),
        )

        val text = OcrText.of(twoBlocks)

        assertThat(text).isEqualTo("first\n\nsecond")
    }

    @Test
    fun `tokens are lowercased and stripped of punctuation`() {
        val punctuated = result(
            lines = listOf(
                OcrLine(
                    words = listOf(
                        word("Total:", 0.1f, 0.1f, 0.2f, 0.13f),
                        word("£1,234.56", 0.25f, 0.1f, 0.45f, 0.13f),
                    ),
                ),
            ),
        )

        val tokens = OcrText.tokens(punctuated)

        assertThat(tokens).containsExactly("total", "1,234.56").inOrder()
    }

    @Test
    fun `a document's text separates pages with a form feed`() {
        val text = OcrText.ofDocument(listOf(result(), result()))

        assertThat(text).contains(OcrText.PAGE_SEPARATOR)
    }

    @Test
    fun `a result with no words has a mean confidence of zero rather than a division by zero`() {
        val empty = OcrPageResult.empty("p1", "en", "test", "1")

        assertThat(empty.meanConfidence).isEqualTo(0f)
        assertThat(empty.words).isEmpty()
    }

    @Test
    fun `a degenerate word box is reported as unusable`() {
        val degenerate = word("x", 0.5f, 0.5f, 0.5f, 0.5f)

        assertThat(degenerate.hasUsableBox).isFalse()
        assertThat(word("x", 0.1f, 0.1f, 0.2f, 0.2f).hasUsableBox).isTrue()
    }
}

/** The PDF text layer (FR-OCR-004). */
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
            assertThat(PdfTextLayer.overlapOf(placed)).isAtLeast(0.8f)
        }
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
}

// SPDX-License-Identifier: AGPL-3.0-or-later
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

    @Test
    fun `alternatives and sharpness survive a round trip, and a word with none writes nothing for them`() {
        val doubtful = word("Inv0ice", 0.1f, 0.1f, 0.3f, 0.13f, confidence = 0.6f)
            .copy(alternatives = listOf("Invoice", "Inv0ice"))
        val sure = word("total", 0.35f, 0.1f, 0.5f, 0.13f)
        val original = result(lines = listOf(OcrLine(listOf(doubtful, sure)))).copy(sharpness = 0.82f)

        val encoded = OcrDocumentCodec.encode(original)
        val decoded = OcrDocumentCodec.decode(encoded)!!

        assertThat(decoded).isEqualTo(original)
        assertThat(decoded.words[0].alternatives).containsExactly("Invoice", "Inv0ice").inOrder()
        assertThat(decoded.sharpness).isEqualTo(0.82f)
        // Only the doubtful word has the key: the file stays as small as it was for the words a model was sure of.
        assertThat(Regex("\"alternatives\"").findAll(encoded).count()).isEqualTo(1)
    }

    @Test
    fun `a version 1 file, written before alternatives and sharpness, still decodes and has neither`() {
        val v1 = """
            {"version":1,"pageId":"p1","languageTag":"en","engine":"paddleocr","engineVersion":"pp-ocrv5-mobile-2",
             "userEdited":false,
             "lines":[{"blockIndex":0,"words":[{"text":"Hello","corners":[0.1,0.1,0.2,0.1,0.2,0.2,0.1,0.2],"confidence":0.9}]}]}
        """.trimIndent()

        val decoded = OcrDocumentCodec.decode(v1)!!

        assertThat(decoded.words.single().text).isEqualTo("Hello")
        assertThat(decoded.words.single().alternatives).isEmpty()
        assertThat(decoded.sharpness).isNull()
        // It is an older file, not the current one: a reader that cares (a backfill) can tell.
        assertThat(OcrDocumentCodec.isCurrentVersion(v1)).isFalse()
        // And what is written from it is version 2.
        assertThat(OcrDocumentCodec.isCurrentVersion(OcrDocumentCodec.encode(decoded))).isTrue()
    }

    @Test
    fun a_correction_keeps_the_picture_its_boxes_were_placed_on() {
        val crop = OcrFrame(
            corners = listOf(Point(0.1f, 0.2f), Point(0.8f, 0.2f), Point(0.8f, 0.9f), Point(0.1f, 0.9f)),
            rotation = 270,
        )
        val original = result(userEdited = true).copy(frame = crop)

        val decoded = OcrDocumentCodec.decode(OcrDocumentCodec.encode(original))!!

        assertThat(decoded.frame).isEqualTo(crop)
    }

    @Test
    fun a_whole_frame_is_kept_as_a_frame_with_no_crop_and_a_result_with_none_stays_without_one() {
        val whole = result(userEdited = true).copy(frame = OcrFrame(corners = null, rotation = 0))

        assertThat(OcrDocumentCodec.decode(OcrDocumentCodec.encode(whole))!!.frame)
            .isEqualTo(OcrFrame(corners = null, rotation = 0))
        assertThat(OcrDocumentCodec.decode(OcrDocumentCodec.encode(result()))!!.frame).isNull()
    }

    @Test
    fun a_stored_frame_this_build_cannot_place_is_read_as_no_frame_and_the_text_is_kept() {
        val text = OcrDocumentCodec.encode(result(userEdited = true).copy(frame = OcrFrame(corners = null, rotation = 90)))
            .replace("\"rotation\":90", "\"rotation\":45")

        val decoded = OcrDocumentCodec.decode(text)!!

        assertThat(decoded.frame).isNull()
        assertThat(decoded.text).isEqualTo("Invoice total")
    }

    @Test
    fun a_page_in_an_unread_script_keeps_its_script_and_languages_and_a_page_with_text_has_none() {
        val unread = OcrPageResult.empty("p", "en", "paddleocr", "5")
            .copy(unreadScript = UnreadScript(UnreadScript.GREEK, listOf("en", "de")))

        val text = OcrDocumentCodec.encode(unread)

        assertThat(OcrDocumentCodec.decode(text)!!.unreadScript).isEqualTo(UnreadScript(UnreadScript.GREEK, listOf("en", "de")))
        assertThat(OcrDocumentCodec.encode(result())).doesNotContain("unreadScript")
        assertThat(OcrDocumentCodec.decode(OcrDocumentCodec.encode(result()))!!.unreadScript).isNull()
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.core.model.Point
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord
import app.openscanner.engine.ocr.ReadingOrder

/**
 * Detection, recognition and reading order, end to end, on a decoded picture (M1 1.8-02, 1.8-03).
 *
 * This is the whole engine without Android: a [PixelImage] goes in and an [OcrPageResult] comes out, so a host test can
 * run the real models over a rendered page and measure the text it reads. [PaddleRecognizer] only adds decoding a JPEG
 * and finding the model files.
 *
 * ## Words from a line recogniser
 *
 * The recogniser reads *lines*; the rest of the app (selection, the PDF text layer, search highlights) wants *words with
 * boxes*. The CTC decoder knows which output time step each character came from, and a time step is a fixed number of
 * pixels of the line, so a word's box is the stretch of the line between the first step of its first character and the
 * last step of its last. That is not the glyph-exact box of a word detector, but it is within a character of it, and it
 * is what a selection handle and a text layer need.
 */
internal class PaddlePipeline(
    private val detector: DbDetector,
    private val recogniser: CtcRecogniser,
    /** Lines whose mean character probability is below this are noise (a texture, a stain) and are dropped. */
    private val minLineConfidence: Float = MIN_LINE_CONFIDENCE,
) {
    fun recognise(
        image: PixelImage,
        pageId: String,
        languageTag: String,
        engine: String,
        engineVersion: String,
    ): OcrPageResult {
        val rects = detector.detect(image)
        if (rects.isEmpty()) return OcrPageResult.empty(pageId, languageTag, engine, engineVersion)

        val read = recogniser.recognise(image, rects)
        val kept = rects.indices.filter { i ->
            val line = read[i]
            line.text.isNotBlank() && line.confidence >= minLineConfidence
        }
        if (kept.isEmpty()) return OcrPageResult.empty(pageId, languageTag, engine, engineVersion)

        val boxes = kept.map { i ->
            val corners = rects[i].corners()
            ReadingOrder.Box(
                left = corners.minOf { it.x } / image.width,
                top = corners.minOf { it.y } / image.height,
                right = corners.maxOf { it.x } / image.width,
                bottom = corners.maxOf { it.y } / image.height,
            )
        }
        val lines = ArrayList<OcrLine>()
        var lineIndex = 0
        ReadingOrder.blocks(boxes).forEachIndexed { blockIndex, block ->
            for (slot in block.lines) {
                val i = kept[slot]
                val words = wordsOf(read[i], rects[i], image, lineIndex, blockIndex)
                if (words.isNotEmpty()) {
                    lines.add(OcrLine(words, blockIndex))
                    lineIndex++
                }
            }
        }
        return OcrPageResult(pageId, lines, languageTag, engine, engineVersion)
    }

    private fun wordsOf(
        line: RecognisedLine,
        rect: OrientedRect,
        image: PixelImage,
        lineIndex: Int,
        blockIndex: Int,
    ): List<OcrWord> {
        val steps = line.contentSteps.coerceAtLeast(1)
        val words = ArrayList<OcrWord>()
        var chars = ArrayList<RecognisedChar>()

        fun finish() {
            if (chars.isEmpty()) return
            val x0 = (chars.first().firstStep.toFloat() / steps).coerceIn(0f, 1f)
            val x1 = ((chars.last().lastStep + 1).toFloat() / steps).coerceIn(x0, 1f)
            val corners = listOf(
                rect.corner(x0 * 2f - 1f, -1f),
                rect.corner(x1 * 2f - 1f, -1f),
                rect.corner(x1 * 2f - 1f, 1f),
                rect.corner(x0 * 2f - 1f, 1f),
            ).map { Point(it.x / image.width, it.y / image.height) }
            words.add(
                OcrWord(
                    text = chars.joinToString("") { it.text },
                    corners = corners,
                    confidence = chars.map { it.probability }.average().toFloat(),
                    lineIndex = lineIndex,
                    blockIndex = blockIndex,
                ),
            )
            chars = ArrayList()
        }

        for (char in line.chars) {
            if (char.text == " ") finish() else chars.add(char)
        }
        finish()
        return words
    }

    private companion object {
        const val MIN_LINE_CONFIDENCE = 0.4f
    }
}

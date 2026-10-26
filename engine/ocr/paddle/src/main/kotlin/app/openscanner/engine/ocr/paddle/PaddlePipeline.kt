// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.paddle

import app.openscanner.core.model.Point
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrRegion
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
        // [checkCancelled] throws once the caller has been cancelled; it is asked between the stages, where the work can stop.
        checkCancelled: () -> Unit = {},
    ): OcrPageResult {
        val rects = detector.detect(image)
        checkCancelled()
        if (rects.isEmpty()) return OcrPageResult.empty(pageId, languageTag, engine, engineVersion)

        val read = recogniser.recognise(image, rects, checkCancelled)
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
        return OcrPageResult(
            pageId = pageId,
            lines = lines,
            languageTag = languageTag,
            engine = engine,
            engineVersion = engineVersion,
            sharpness = pageSharpness(kept.map { read[it] }),
        )
    }

    /**
     * Reads only [region] of [image] (M1 1.21-02): the part is cut out, read like a page of its own, and the words are put
     * back where they were on the whole page. A region too small for the detector to find anything in is read as one line, which
     * is what a single word the person pointed at is.
     */
    fun recogniseRegion(
        image: PixelImage,
        region: OcrRegion,
        pageId: String,
        languageTag: String,
        engine: String,
        engineVersion: String,
        checkCancelled: () -> Unit = {},
    ): OcrPageResult {
        val left = (region.left * image.width).toInt().coerceIn(0, image.width - 1)
        val top = (region.top * image.height).toInt().coerceIn(0, image.height - 1)
        val right = (region.right * image.width).toInt().coerceIn(left + 1, image.width)
        val bottom = (region.bottom * image.height).toInt().coerceIn(top + 1, image.height)
        val crop = image.crop(left, top, right - left, bottom - top)
        val local = recognise(crop, pageId, languageTag, engine, engineVersion, checkCancelled)
        val result = if (local.isEmpty) {
            readAsOneLine(crop, pageId, languageTag, engine, engineVersion, checkCancelled)
        } else {
            local
        }
        // Back to fractions of the whole page: the crop's fraction scaled to the region's share of the page, then shifted.
        val sx = (right - left).toFloat() / image.width
        val sy = (bottom - top).toFloat() / image.height
        val ox = left.toFloat() / image.width
        val oy = top.toFloat() / image.height
        return result.copy(
            lines = result.lines.map { line ->
                line.copy(
                    words = line.words.map { word ->
                        word.copy(corners = word.corners.map { Point(ox + it.x * sx, oy + it.y * sy) })
                    },
                )
            },
        )
    }

    /** The whole of [crop] read as a single line of text, for a region the detector found no line in. */
    private fun readAsOneLine(
        crop: PixelImage,
        pageId: String,
        languageTag: String,
        engine: String,
        engineVersion: String,
        checkCancelled: () -> Unit,
    ): OcrPageResult {
        val rect = OrientedRect(
            center = Pt(crop.width / 2f, crop.height / 2f),
            u = Pt(1f, 0f),
            v = Pt(0f, 1f),
            halfLength = crop.width / 2f,
            halfHeight = crop.height / 2f,
        )
        val line = recogniser.recognise(crop, listOf(rect), checkCancelled).first()
        if (line.text.isBlank()) return OcrPageResult.empty(pageId, languageTag, engine, engineVersion)
        val words = wordsOf(line, rect, crop, 0, 0)
        if (words.isEmpty()) return OcrPageResult.empty(pageId, languageTag, engine, engineVersion)
        return OcrPageResult(
            pageId = pageId,
            lines = listOf(OcrLine(words, 0)),
            languageTag = languageTag,
            engine = engine,
            engineVersion = engineVersion,
            sharpness = line.sharpness,
        )
    }

    /** The page's sharpness: the middle of the lines' own, so a few blurred lines (a stain, a fold) do not decide it. */
    private fun pageSharpness(lines: List<RecognisedLine>): Float? {
        val values = lines.mapNotNull { it.sharpness }.sorted()
        if (values.size < MIN_SHARPNESS_LINES) return values.firstOrNull()
        return values[values.size / 2]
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
                    alternatives = alternativesOf(chars, line),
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

    /**
     * Other readings of a word the model was not sure of, at most [MAX_ALTERNATIVES], and none for a word it was sure of.
     *
     * First the beam search's readings of the word's own stretch of the line ([CtcBeam]), which can differ from the greedy
     * reading in several places at once; then, to fill up, the word with one character swapped for the model's next best at that
     * place, a swap counting only when the second choice was a real contender (at least [MIN_RATIO] as likely as the first).
     */
    private fun alternativesOf(chars: List<RecognisedChar>, line: RecognisedLine): List<String> {
        val confidence = chars.map { it.probability }.average().toFloat()
        if (confidence >= SURE) return emptyList()
        val original = chars.joinToString("") { it.text }
        val beam = line.readings(chars.first().firstStep, chars.last().lastStep)
            .filter { (text, share) -> text != original && share >= MIN_BEAM_SHARE }
            .map { it.first }
        val options = ArrayList<Pair<Float, String>>()
        chars.forEachIndexed { index, char ->
            for ((text, probability) in char.alternatives) {
                val ratio = probability / char.probability.coerceAtLeast(MIN_PROBABILITY)
                if (ratio < MIN_RATIO) continue
                val swapped = chars.mapIndexed { i, c -> if (i == index) text else c.text }.joinToString("")
                if (swapped != original) options.add(ratio to swapped)
            }
        }
        val swaps = options.sortedByDescending { it.first }.map { it.second }
        return (beam + swaps).distinct().take(MAX_ALTERNATIVES)
    }

    private companion object {
        const val MIN_LINE_CONFIDENCE = 0.4f
        const val SURE = 0.93f
        const val MIN_RATIO = 0.04f
        const val MIN_PROBABILITY = 0.001f
        const val MAX_ALTERNATIVES = 3

        /** A beam reading is offered when it holds at least this share of the probability of the readings found. */
        const val MIN_BEAM_SHARE = 0.03f
        const val MIN_SHARPNESS_LINES = 3
    }
}

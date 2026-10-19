// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrWord

/**
 * Turning recognised words into the PDF's invisible text layer (FR-OCR-004).
 *
 * This lives in the PDF engine rather than in OCR because it is the *writer's* concern: the PDF
 * needs text, so the PDF is what depends on the OCR contract, never the other way round. It used to
 * sit in `engine:ocr:api`, which made the OCR contract depend on the PDF engine to describe its own
 * output — a direction `checkModuleGraph` now rejects.
 *
 * The acceptance criterion is that extracted text matches what OCR read with an overlap above 0.8, and
 * that number is decided here rather than in the writer: the writer places a `Tj` run where it is
 * told, and getting the run's own extent to match the word's box is this conversion's job.
 *
 * Two decisions worth stating, because both are visible in the extracted text:
 *
 * - **words are grouped into lines before placement.** A PDF viewer extracts text in the order the
 *   content stream draws it, so drawing word by word in reading order gives the right string; drawing
 *   them in box order does not. Grouping also lets a line be drawn as one run with one font size, which
 *   is what keeps a line's baseline from wobbling between words.
 * - **a word's box is grown vertically, not shrunk.** The font size comes from the box's height, and a
 *   box measured tightly around x-height glyphs - "sun" has no ascender and no descender - would give a
 *   font too small to cover the word's real extent. Adding a little height is the conservative
 *   direction: an oversized invisible glyph still selects, an undersized one leaves a gap.
 */
object PdfTextLayer {
    /**
     * The layer for one page, or an empty list when there is nothing to draw.
     *
     * @param minimumConfidence words below this are dropped. A recogniser that is unsure produces
     *   plausible-looking nonsense, and nonsense in a search index is worse than a missing word: it
     *   makes a document match a query it has nothing to do with.
     */
    fun of(
        result: OcrPageResult,
        minimumConfidence: Float = DEFAULT_MINIMUM_CONFIDENCE,
    ): List<PdfWord> {
        if (result.isEmpty) return emptyList()
        // Blocks first, then lines within a block: reading order, which is also draw order.
        val byBlock = result.lines.groupBy { it.blockIndex }.toSortedMap()
        return byBlock.values.flatMap { lines ->
            lines.sortedBy { line -> line.bounds?.get(1) ?: 0f }
                .flatMap { line -> wordsOf(line, minimumConfidence) }
        }
    }

    /** One line's words, in left-to-right order, as the layer sees them. */
    private fun wordsOf(line: OcrLine, minimumConfidence: Float): List<PdfWord> {
        val usable = line.words
            .filter { it.hasUsableBox && it.text.isNotBlank() && it.confidence >= minimumConfidence }
            .sortedBy { it.bounds[0] }
        if (usable.isEmpty()) return emptyList()

        return usable.map { word ->
            val box = word.bounds
            val height = box[3] - box[1]
            // Grow the box vertically so a word without ascenders or descenders still gets a font size
            // that covers its real extent. Clamped to the page so a box at the very top or bottom does
            // not extend past it.
            val padding = height * VERTICAL_PADDING
            val top = (box[1] - padding).coerceAtLeast(0f)
            val bottom = (box[3] + padding).coerceAtMost(1f)
            PdfWord(
                text = word.text,
                left = box[0].coerceIn(0f, 1f),
                top = top,
                right = box[2].coerceIn(0f, 1f),
                bottom = bottom.coerceAtLeast(top + MINIMUM_HEIGHT),
                confidence = word.confidence,
            )
        }
    }

    /**
     * The layer for a document's pages, in page order.
     *
     * The writer expects one entry per page, so an empty list for a page means "this page has no text"
     * - which is a different statement from "this export carries no text layer at all", and the writer
     * distinguishes them.
     */
    fun ofDocument(
        pages: List<OcrPageResult?>,
        minimumConfidence: Float = DEFAULT_MINIMUM_CONFIDENCE,
    ): List<List<PdfWord>> = pages.map { result ->
        if (result == null) emptyList() else of(result, minimumConfidence)
    }

    /**
     * How closely a placed run matches the word it stands for: the intersection over union of the run's rectangle and the
     * word's own box (FR-OCR-004's `IoU >= 0.8`, M1 1.8-13).
     *
     * An earlier version of this measure compared the run's height with itself, so that term was always 1 and the number
     * said nothing about the box; it also let the vertical growth in [of] through unchecked. Measured against the source
     * box, the growth has a price - a word grown by [VERTICAL_PADDING] on each side has an IoU of `1 / (1 + 2 * padding)` -
     * and the padding is set so that price stays above 0.8.
     */
    fun overlapOf(placed: PdfWord, source: OcrWord): Float {
        val box = source.bounds
        val overlapWidth = minOf(placed.right, box[2]) - maxOf(placed.left, box[0])
        val overlapHeight = minOf(placed.bottom, box[3]) - maxOf(placed.top, box[1])
        if (overlapWidth <= 0f || overlapHeight <= 0f) return 0f
        val intersection = overlapWidth * overlapHeight
        val union = (placed.right - placed.left) * (placed.bottom - placed.top) +
            (box[2] - box[0]) * (box[3] - box[1]) - intersection
        return if (union <= 0f) 0f else (intersection / union).coerceIn(0f, 1f)
    }

    /** Words a PDF viewer could not select usefully, which the diagnostics screen counts. */
    fun unusableWords(result: OcrPageResult): Int =
        result.words.count { !it.hasUsableBox || it.text.isBlank() }

    /** The default floor; a recogniser below this is guessing. */
    const val DEFAULT_MINIMUM_CONFIDENCE = 0.30f

    /** Each side; small enough that a grown box still overlaps its word by more than 0.8 (see [overlapOf]). */
    private const val VERTICAL_PADDING = 0.08f
    private const val MINIMUM_HEIGHT = 1e-3f
}

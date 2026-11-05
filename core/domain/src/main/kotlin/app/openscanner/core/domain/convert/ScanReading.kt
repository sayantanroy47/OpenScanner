// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.layout.LayoutLine
import app.openscanner.engine.ocr.layout.LayoutPage
import app.openscanner.engine.ocr.layout.LayoutSegment
import app.openscanner.engine.ocr.layout.LayoutWord
import app.openscanner.engine.ocr.layout.layoutLineOf

/** A word read with less confidence than this is marked as unsure in the review of recognised text (G-005). */
internal const val UNSURE_WORD_CONFIDENCE = 0.6f

/**
 * One scanned page's text as the recogniser read it, before the document is written (A5-009, G-005).
 *
 * [text] is the page's text with one line a line of the page, as the review shows it. [unsure] are the character ranges in [text] of the
 * words the recogniser was least sure of. [layout] is the same text in the shape the document is built from, so an edit to [text] keeps
 * the place each line had on the page.
 */
class ScannedPage internal constructor(
    val index: Int,
    val text: String,
    val unsure: List<IntRange>,
    internal val layout: LayoutPage,
    internal val widthPt: Float,
    internal val heightPt: Float,
) {
    /**
     * This page with [edited] as its text. Each line of [edited] takes the box of the line at the same place on the page; a line added
     * below the last one is set under it. A blank line is dropped. The words are no longer marked as unsure, since the person has read them.
     */
    fun edited(edited: String): ScannedPage {
        val lines = edited.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        val boxes = layout.lines
        val placed = lines.mapIndexed { position, line ->
            val box = boxes.getOrNull(position)
            if (box != null) {
                LayoutLine(
                    text = line,
                    left = box.left,
                    top = box.top,
                    right = box.right,
                    bottom = box.bottom,
                    segments = listOf(LayoutSegment(box.left, box.right, line)),
                    bold = box.bold,
                )
            } else {
                extraLine(line, position - boxes.size + 1, boxes.lastOrNull())
            }
        }
        return ScannedPage(
            index = index,
            // The text is kept as the person wrote it, so the field they type in does not reflow under them.
            text = edited,
            unsure = emptyList(),
            layout = LayoutPage(placed, layout.figures),
            widthPt = widthPt,
            heightPt = heightPt,
        )
    }

    /** A line the person added past the page's own lines: set under the last of them, or from the top of a page with none. */
    private fun extraLine(text: String, below: Int, last: LayoutLine?): LayoutLine {
        val height = last?.height?.takeIf { it > 0f } ?: DEFAULT_LINE_HEIGHT
        val top = (last?.bottom ?: TOP_MARGIN) + below * height
        val left = last?.left ?: LEFT_MARGIN
        val right = last?.right ?: (1f - LEFT_MARGIN)
        return LayoutLine(text, left, top, right, top + height, listOf(LayoutSegment(left, right, text)))
    }

    private companion object {
        const val DEFAULT_LINE_HEIGHT = 0.02f
        const val TOP_MARGIN = 0.05f
        const val LEFT_MARGIN = 0.08f
    }
}

/**
 * The text read from the scanned pages of a PDF, held until the document is written, so the person can check it first (A5-009, G-005).
 * It holds only the pages that had no text of their own and were read by the recogniser.
 */
class ScanReading internal constructor(
    /** The pages that were read, in page order. */
    val pages: List<ScannedPage>,
    /** The language the recogniser was asked for, as a BCP 47 tag: the language the recognised text is set in. */
    val languageTag: String,
) {
    /** The read page at [index] of the PDF, or null when that page was not read. */
    fun page(index: Int): ScannedPage? = pages.firstOrNull { it.index == index }

    /** The reading with the page at [page]'s index replaced by [page], which is how an edit is kept. */
    fun withPage(page: ScannedPage): ScanReading =
        ScanReading(pages.map { if (it.index == page.index) page else it }, languageTag)

    /** True when no page was read: nothing to review. */
    val isEmpty: Boolean get() = pages.isEmpty()
}

/**
 * The scanned page of an OCR result [result] on the page at [index], which is [widthPt] by [heightPt] points.
 *
 * Only the words with a usable box are kept, and a line with none is left out, both as the layout adapter leaves them out, so the text
 * shown and the layout built from it are the same lines. The words are joined with a space in each line, as the layout joins them.
 */
internal fun scannedPageOf(index: Int, widthPt: Float, heightPt: Float, result: OcrPageResult): ScannedPage {
    val text = StringBuilder()
    val unsure = ArrayList<IntRange>()
    val lines = ArrayList<LayoutLine>()
    for (line in result.lines) {
        val words = line.words.filter { it.text.isNotBlank() && it.hasUsableBox }
        val layoutLine = layoutLineOf(
            words.map { word ->
                val box = word.bounds
                LayoutWord(word.text, box[0], box[1], box[2], box[3])
            },
        ) ?: continue
        if (lines.isNotEmpty()) text.append('\n')
        words.forEachIndexed { position, word ->
            if (position > 0) text.append(' ')
            val start = text.length
            text.append(word.text)
            if (word.confidence < UNSURE_WORD_CONFIDENCE) unsure += start until text.length
        }
        lines += layoutLine
    }
    return ScannedPage(
        index = index,
        text = text.toString(),
        unsure = unsure,
        layout = LayoutPage(lines),
        widthPt = widthPt,
        heightPt = heightPt,
    )
}

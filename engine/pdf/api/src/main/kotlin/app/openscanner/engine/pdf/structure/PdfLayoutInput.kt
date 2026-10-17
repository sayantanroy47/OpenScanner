// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.structure

import app.openscanner.engine.ocr.layout.LayoutBox
import app.openscanner.engine.ocr.layout.LayoutLine
import app.openscanner.engine.ocr.layout.LayoutPage
import app.openscanner.engine.ocr.layout.LayoutWord
import app.openscanner.engine.ocr.layout.layoutLineOf
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize

/**
 * A page's own text layer as the layout analyser reads it (M3 5.2).
 *
 * The viewer gives the characters of a page in reading order with their boxes in points. A line ends at the viewer's newline
 * mark, and a word ends at a space or at a character with no box. Each word's box is then turned into page fractions, and the
 * line is built the same way an OCR line is, so one analyser serves a scan and a born-digital page.
 *
 * Two things the text layer knows that an OCR result does not: which characters are set in a bold font (a line is bold when most
 * of its drawn characters are), and where the pictures are (each becomes a figure, in page fractions).
 *
 * A page with no characters, or a page of zero size, has no lines.
 */
fun PdfPageText.toLayoutPage(pageSize: PdfSize): LayoutPage {
    if (pageSize.width <= 0f || pageSize.height <= 0f || size == 0) return LayoutPage(emptyList(), figuresOf(pageSize))
    val lines = ArrayList<LayoutLine>()
    val words = ArrayList<LayoutWord>()
    val word = StringBuilder()
    var left = 0f
    var top = 0f
    var right = 0f
    var bottom = 0f
    var drawn = 0
    var boldDrawn = 0

    fun endWord() {
        if (word.isNotBlank()) {
            words += LayoutWord(
                text = word.toString(),
                left = left / pageSize.width,
                top = top / pageSize.height,
                right = right / pageSize.width,
                bottom = bottom / pageSize.height,
            )
        }
        word.setLength(0)
    }

    fun endLine() {
        endWord()
        val line = layoutLineOf(words.toList())
        if (line != null) lines += line.copy(bold = drawn > 0 && boldDrawn * 2 > drawn)
        words.clear()
        drawn = 0
        boldDrawn = 0
    }

    for (index in 0 until size) {
        val codePoint = codePoints[index]
        if (codePoint == PdfPageText.NEWLINE) {
            endLine()
            continue
        }
        val box = box(index)
        if (Character.isWhitespace(codePoint) || box.isEmpty) {
            endWord()
            continue
        }
        if (!Character.isWhitespace(codePoint)) {
            drawn++
            if (isBold(index)) boldDrawn++
        }
        if (word.isEmpty()) {
            left = box.left
            top = box.top
            right = box.right
            bottom = box.bottom
        } else {
            left = minOf(left, box.left)
            top = minOf(top, box.top)
            right = maxOf(right, box.right)
            bottom = maxOf(bottom, box.bottom)
        }
        word.appendCodePoint(codePoint)
    }
    endLine()
    return LayoutPage(lines, figuresOf(pageSize))
}

/** The page's pictures as page fractions, from the points the viewer reports. Empty boxes are dropped. */
private fun PdfPageText.figuresOf(pageSize: PdfSize): List<LayoutBox> {
    if (pageSize.width <= 0f || pageSize.height <= 0f) return emptyList()
    return images.filter { !it.isEmpty }.map { rect ->
        LayoutBox(
            left = rect.left / pageSize.width,
            top = rect.top / pageSize.height,
            right = rect.right / pageSize.width,
            bottom = rect.bottom / pageSize.height,
        )
    }
}

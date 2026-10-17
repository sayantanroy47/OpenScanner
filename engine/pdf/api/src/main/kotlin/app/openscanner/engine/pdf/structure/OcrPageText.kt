// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.structure

import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.pdf.viewer.PdfPageText
import app.openscanner.engine.pdf.viewer.PdfSize

/**
 * A recognised page in the shape the viewer reads a page's text in (M3 5.2, FR-OCR-008).
 *
 * When a PDF's own text is unusable, selection, copy and search read the OCR text instead. The viewer's code is the same either
 * way, because this turns the words into characters with boxes in points, as [PdfPageText] holds them: each word's characters
 * share the word's box, split evenly, a space sits between two words, and a newline ends each line. The boxes are approximate
 * inside a word, which is the price of a text layer read off the picture, and the words and their places are the recogniser's.
 */
fun OcrPageResult.toPdfPageText(pageSize: PdfSize): PdfPageText {
    if (pageSize.width <= 0f || pageSize.height <= 0f) return PdfPageText.EMPTY
    val codes = ArrayList<Int>()
    val boxes = ArrayList<Float>()
    fun add(code: Int, left: Float, top: Float, right: Float, bottom: Float) {
        codes += code
        boxes += left
        boxes += top
        boxes += right
        boxes += bottom
    }
    for (line in lines) {
        var previousRight: Float? = null
        for (word in line.words) {
            if (!word.hasUsableBox || word.text.isBlank()) continue
            val b = word.bounds
            val left = b[0] * pageSize.width
            val top = b[1] * pageSize.height
            val right = b[2] * pageSize.width
            val bottom = b[3] * pageSize.height
            val gapLeft = previousRight
            if (gapLeft != null) add(SPACE, gapLeft, top, left, bottom)
            val chars = word.text.codePoints().toArray()
            chars.forEachIndexed { k, code ->
                val x0 = left + (right - left) * k / chars.size
                val x1 = left + (right - left) * (k + 1) / chars.size
                add(code, x0, top, x1, bottom)
            }
            previousRight = right
        }
        add(PdfPageText.NEWLINE, 0f, 0f, 0f, 0f)
    }
    return PdfPageText(codes.toIntArray(), boxes.toFloatArray())
}

private const val SPACE = 32

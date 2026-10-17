// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.annot.PdfQuad
import app.openscanner.engine.pdf.annot.PdfTextQuads
import kotlin.math.max
import kotlin.math.min

/**
 * Which characters a text markup covers (M3 3.3, FR-ANN-001). The person drags from one character to another; the markup is one
 * quad per line it crosses, taken from the characters' structured-text quads, so it follows a skewed or rotated line.
 *
 * Pure, over the characters of one page, so the choice of characters and the quads are tested without a document.
 */
internal object AnnotateTextSelection {
    /** The index of the character nearest [point], or null when the page has no characters. A character the point is inside wins. */
    fun nearestCharacter(text: PdfTextQuads, point: PdfPoint): Int? {
        var best: Int? = null
        var bestDistance = Float.MAX_VALUE
        for (index in 0 until text.size) {
            if (text.codePoints[index] == PdfTextQuads.NEWLINE) continue
            val quad = text.quad(index)
            val distance = distanceToBounds(quad, point)
            if (distance < bestDistance) {
                bestDistance = distance
                best = index
            }
        }
        return best
    }

    /**
     * The quads of the characters from [from] to [to], both included, in either order. One quad per line: the line's first
     * character's upper-left and lower-left, and its last character's upper-right and lower-right. Leading and trailing spaces
     * are left out of a line, and a line with nothing else in it adds no quad.
     */
    fun quadsBetween(text: PdfTextQuads, from: Int, to: Int): List<PdfQuad> {
        if (text.size == 0) return emptyList()
        val low = max(0, min(from, to))
        val high = min(text.size - 1, max(from, to))
        if (low > high) return emptyList()
        val quads = ArrayList<PdfQuad>()
        var lineStart = -1
        var lineEnd = -1
        for (index in low..high) {
            if (text.codePoints[index] == PdfTextQuads.NEWLINE) {
                addLine(text, lineStart, lineEnd, quads)
                lineStart = -1
                lineEnd = -1
                continue
            }
            if (lineStart < 0) lineStart = index
            lineEnd = index
        }
        addLine(text, lineStart, lineEnd, quads)
        return quads
    }

    private fun addLine(text: PdfTextQuads, start: Int, end: Int, into: MutableList<PdfQuad>) {
        if (start < 0 || end < start) return
        var first = start
        var last = end
        while (first <= last && isSpace(text.codePoints[first])) first++
        while (last >= first && isSpace(text.codePoints[last])) last--
        if (first > last) return
        val a = text.quad(first)
        val b = text.quad(last)
        into += PdfQuad(a.upperLeft, b.upperRight, a.lowerLeft, b.lowerRight)
    }

    private fun isSpace(code: Int): Boolean = code <= ' '.code

    /** Zero when [point] is inside the quad's box; otherwise the distance to the nearest edge of it. */
    private fun distanceToBounds(quad: PdfQuad, point: PdfPoint): Float {
        val box = quad.bounds()
        val dx = max(max(box.left - point.x, 0f), point.x - box.right)
        val dy = max(max(box.top - point.y, 0f), point.y - box.bottom)
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }
}

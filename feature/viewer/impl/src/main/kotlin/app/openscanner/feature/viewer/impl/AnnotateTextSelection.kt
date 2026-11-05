// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.annot.PdfQuad
import app.openscanner.engine.pdf.annot.PdfTextQuads
import app.openscanner.engine.pdf.viewer.PdfRect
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
        // Every character of the page is measured on each move of a drag, so the quads are read from their values, not as objects.
        for (index in 0 until text.size) {
            if (text.codePoints[index] == PdfTextQuads.NEWLINE) continue
            val distance = distanceToBounds(text.quads, index * QUAD_VALUES, point)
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

    /**
     * The box of each line of text on the page, in page points, from its characters: a line ends at a newline. The smart pen
     * reads a stroke across one of these as a strike-through.
     */
    fun lineBounds(text: PdfTextQuads): List<PdfRect> {
        val lines = ArrayList<PdfRect>()
        var box: PdfRect? = null
        for (index in 0 until text.size) {
            if (text.codePoints[index] == PdfTextQuads.NEWLINE) {
                box?.let { lines += it }
                box = null
                continue
            }
            val bounds = text.quad(index).bounds()
            val current = box
            box = if (current == null) {
                bounds
            } else {
                PdfRect(
                    min(current.left, bounds.left),
                    min(current.top, bounds.top),
                    max(current.right, bounds.right),
                    max(current.bottom, bounds.bottom),
                )
            }
        }
        box?.let { lines += it }
        return lines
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
        // A line in a right-to-left script runs from its last character to its first, going left on the page: the corners the quad takes
        // from each end swap, or the quad crosses itself (a bow-tie that a reader draws as a twisted highlight) (A7b-008). The direction is
        // read from the positions, so a line whose characters come in either order is right.
        val ax = (a.upperLeft.x + a.lowerRight.x) / 2f
        val bx = (b.upperLeft.x + b.lowerRight.x) / 2f
        val ay = (a.upperLeft.y + a.lowerRight.y) / 2f
        val by = (b.upperLeft.y + b.lowerRight.y) / 2f
        val alongX = a.upperRight.x - a.upperLeft.x
        val alongY = a.upperRight.y - a.upperLeft.y
        val progress = (bx - ax) * alongX + (by - ay) * alongY
        if (progress < 0f) {
            into += PdfQuad(b.upperLeft, a.upperRight, b.lowerLeft, a.lowerRight)
        } else {
            into += PdfQuad(a.upperLeft, b.upperRight, a.lowerLeft, b.lowerRight)
        }
    }

    private fun isSpace(code: Int): Boolean = code <= ' '.code

    /**
     * The distance from [point] to the bounds of the quad at [at] in [quads] (eight values: four corners, x then y). Zero when [point] is
     * inside the bounds; otherwise the distance to the nearest edge. It is the distance [PdfQuad.bounds] gives, worked out from the values
     * without building the quad.
     */
    private fun distanceToBounds(quads: FloatArray, at: Int, point: PdfPoint): Float {
        var left = quads[at]
        var right = left
        var top = quads[at + 1]
        var bottom = top
        for (corner in 1 until CORNERS) {
            val x = quads[at + 2 * corner]
            val y = quads[at + 2 * corner + 1]
            left = min(left, x)
            right = max(right, x)
            top = min(top, y)
            bottom = max(bottom, y)
        }
        val dx = max(max(left - point.x, 0f), point.x - right)
        val dy = max(max(top - point.y, 0f), point.y - bottom)
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    /** The values of one character's quad in [PdfTextQuads.quads]: four corners of two coordinates each. */
    private const val QUAD_VALUES = 8
    private const val CORNERS = 4
}

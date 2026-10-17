// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.viewer.PdfRect
import kotlin.math.min

/** The marks the flat-form toolbar places on a page that has no fields (M4 4.1, FR-FRM-002). */
enum class FlatMarkKind {
    /** Typed text in a box. */
    TEXT,

    /** Typed text, one character to each cell of a comb. */
    COMB_TEXT,

    /** A tick. */
    CHECK,

    /** A cross. */
    CROSS,

    /** A filled dot. */
    DOT,

    /** A straight line, such as a blank to write on. */
    LINE,

    /** The date, typed as text. */
    DATE,
}

/**
 * The annotations a flat-form mark is written as (M4 4.1, FR-FRM-002). Each mark is an ordinary PDF annotation, so it is saved with the
 * file, can be removed, and is flattened into the page when the person asks for a flattened copy.
 *
 * Geometry is in points from the top-left corner of the page, as the viewer's geometry is. Every function here is pure, so the shape a
 * mark is drawn with is pinned by the tests and not by the screen.
 */
object FlatMarks {
    /** The text box a new text mark gets, in points. */
    const val TEXT_WIDTH: Float = 160f
    const val TEXT_HEIGHT: Float = 18f

    /** The square a tick, cross or dot is drawn in, in points. */
    const val MARK_SIZE: Float = 16f

    /** The length of a new line, in points. */
    const val LINE_LENGTH: Float = 120f

    private const val MIN_FONT_SIZE = 6f
    private const val MAX_FONT_SIZE = 72f
    private const val TEXT_FILL = 0.8f
    private const val DOT_FRACTION = 0.4f
    private const val INK_FRACTION = 0.12f
    private const val MIN_INK = 1f
    private const val MAX_INK = 4f
    private const val LINE_PAD = 2f
    private const val LINE_WIDTH = 0.8f

    /** A box of [width] by [height] points with its top-left corner at ([x], [y]). */
    fun boxAt(x: Float, y: Float, width: Float, height: Float): PdfRect = PdfRect(x, y, x + width, y + height)

    /** The font size of text in a box of [height] points: most of the box, kept within a size a page prints. */
    fun fontSizeFor(height: Float): Float = (height * TEXT_FILL).coerceIn(MIN_FONT_SIZE, MAX_FONT_SIZE)

    /** One text annotation holding [text] in [rect]. Empty when the text is blank or the box has no area. */
    fun text(page: Int, rect: PdfRect, text: String, color: PdfColor = PdfColor.BLACK): List<PdfAnnotation> {
        if (text.isBlank() || rect.isEmpty) return emptyList()
        return listOf(
            PdfAnnotation(
                id = 0,
                page = page,
                kind = AnnotationKind.FREE_TEXT,
                rect = rect,
                color = color,
                contents = text,
                fontSize = fontSizeFor(rect.height),
            ),
        )
    }

    /**
     * The characters of [text] written one to each cell of a comb of [count] cells across [rect]. Each character is its own annotation
     * in its own cell, so the characters stay where the printed boxes are. Empty when the comb has no cells.
     */
    fun comb(page: Int, rect: PdfRect, count: Int, text: String, color: PdfColor = PdfColor.BLACK): List<PdfAnnotation> =
        CombCells.layout(text, rect, count).map { (char, cell) ->
            PdfAnnotation(
                id = 0,
                page = page,
                kind = AnnotationKind.FREE_TEXT,
                rect = cell,
                color = color,
                contents = char.toString(),
                fontSize = fontSizeFor(cell.height),
            )
        }

    /** A tick drawn inside [rect]: one stroke from the left, down to the bottom and up to the top right. */
    fun check(page: Int, rect: PdfRect, color: PdfColor = PdfColor.BLACK): PdfAnnotation {
        val stroke = listOf(
            at(rect, 0.15f, 0.55f),
            at(rect, 0.40f, 0.80f),
            at(rect, 0.85f, 0.20f),
        )
        return ink(page, rect, listOf(stroke), color)
    }

    /** A cross drawn inside [rect]: two strokes that meet in the middle. */
    fun cross(page: Int, rect: PdfRect, color: PdfColor = PdfColor.BLACK): PdfAnnotation {
        val strokes = listOf(
            listOf(at(rect, 0.20f, 0.20f), at(rect, 0.80f, 0.80f)),
            listOf(at(rect, 0.80f, 0.20f), at(rect, 0.20f, 0.80f)),
        )
        return ink(page, rect, strokes, color)
    }

    /** A filled dot in the middle of [rect]: a circle with no border, filled with [color]. */
    fun dot(page: Int, rect: PdfRect, color: PdfColor = PdfColor.BLACK): PdfAnnotation {
        val side = min(rect.width, rect.height) * DOT_FRACTION
        val centre = at(rect, 0.5f, 0.5f)
        val dotRect = PdfRect(centre.x - side / 2f, centre.y - side / 2f, centre.x + side / 2f, centre.y + side / 2f)
        return PdfAnnotation(
            id = 0,
            page = page,
            kind = AnnotationKind.ELLIPSE,
            rect = dotRect,
            color = color,
            borderWidth = 0f,
            fill = color,
        )
    }

    /** A line along the bottom of [rect], from its left edge to its right edge. */
    fun line(page: Int, rect: PdfRect, color: PdfColor = PdfColor.BLACK): PdfAnnotation = PdfAnnotation(
        id = 0,
        page = page,
        kind = AnnotationKind.LINE,
        rect = PdfRect(rect.left, rect.bottom - LINE_PAD, rect.right, rect.bottom + LINE_PAD),
        color = color,
        borderWidth = LINE_WIDTH,
        vertices = listOf(PdfPoint(rect.left, rect.bottom), PdfPoint(rect.right, rect.bottom)),
    )

    /**
     * The box a mark of [kind] is placed in when the person taps at ([x], [y]) on a page. A comb is [combCount] cells wide, at least one.
     */
    fun defaultRect(kind: FlatMarkKind, x: Float, y: Float, combCount: Int = CombCells.MIN_CELLS): PdfRect = when (kind) {
        FlatMarkKind.TEXT, FlatMarkKind.DATE -> boxAt(x, y, TEXT_WIDTH, TEXT_HEIGHT)
        FlatMarkKind.COMB_TEXT -> boxAt(x, y, TEXT_HEIGHT * combCount.coerceAtLeast(CombCells.MIN_CELLS), TEXT_HEIGHT)
        FlatMarkKind.CHECK, FlatMarkKind.CROSS, FlatMarkKind.DOT -> boxAt(x, y, MARK_SIZE, MARK_SIZE)
        FlatMarkKind.LINE -> boxAt(x, y, LINE_LENGTH, TEXT_HEIGHT)
    }

    private fun at(rect: PdfRect, fx: Float, fy: Float): PdfPoint =
        PdfPoint(rect.left + rect.width * fx, rect.top + rect.height * fy)

    private fun ink(page: Int, rect: PdfRect, strokes: List<List<PdfPoint>>, color: PdfColor): PdfAnnotation = PdfAnnotation(
        id = 0,
        page = page,
        kind = AnnotationKind.INK,
        rect = rect,
        color = color,
        borderWidth = (min(rect.width, rect.height) * INK_FRACTION).coerceIn(MIN_INK, MAX_INK),
        strokes = strokes,
    )
}

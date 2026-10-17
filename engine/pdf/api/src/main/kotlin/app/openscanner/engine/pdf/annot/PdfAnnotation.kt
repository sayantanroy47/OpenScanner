// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.annot

import app.openscanner.engine.pdf.viewer.PdfRect

/**
 * The annotation kinds the app writes and reads back (M3 3.3, FR-ANN-001 to FR-ANN-004). The [pdfType] is the number MuPDF
 * gives the subtype, so the native side and this list agree without a name lookup.
 */
enum class AnnotationKind(val pdfType: Int) {
    /** A sticky note: an icon on the page, with its text in [PdfAnnotation.contents]. */
    NOTE(0),

    /** A text box: text written on the page in [PdfAnnotation.fontSize] and the colour of [PdfAnnotation.color]. */
    FREE_TEXT(2),

    LINE(3),
    RECTANGLE(4),
    ELLIPSE(5),
    POLYGON(6),
    POLYLINE(7),
    HIGHLIGHT(8),
    UNDERLINE(9),
    SQUIGGLY(10),
    STRIKE_OUT(11),

    /** Free ink: one or more strokes of points. */
    INK(15),

    /** A picture placed on the page: a stamp whose appearance is [PdfAnnotation.image]. */
    STAMP(13),
    ;

    /** True for the kinds that mark up text: their geometry is quads, not a shape. */
    val isTextMarkup: Boolean get() = this == HIGHLIGHT || this == UNDERLINE || this == SQUIGGLY || this == STRIKE_OUT

    companion object {
        /** The kind for a MuPDF subtype number, or null for a subtype the app does not write (links, stamps, widgets...). */
        fun fromPdfType(type: Int): AnnotationKind? = entries.firstOrNull { it.pdfType == type }
    }
}

/** How the end of a line is drawn. The pdf values are the ones the PDF specification names. */
enum class PdfLineEnding(val pdfValue: Int) {
    NONE(0),
    OPEN_ARROW(4),
    CLOSED_ARROW(5),
    ;

    companion object {
        fun fromPdfValue(value: Int): PdfLineEnding = entries.firstOrNull { it.pdfValue == value } ?: NONE
    }
}

/** An RGB colour, each component from 0 to 1. */
data class PdfColor(val red: Float, val green: Float, val blue: Float) {
    init {
        require(listOf(red, green, blue).all { it in 0f..1f }) { "A colour component is between 0 and 1" }
    }

    companion object {
        val BLACK = PdfColor(0f, 0f, 0f)
    }
}

data class PdfPoint(val x: Float, val y: Float)

/** A quadrilateral on a page, as text markups use: its four corners, in the order the PDF specification gives them. */
data class PdfQuad(
    val upperLeft: PdfPoint,
    val upperRight: PdfPoint,
    val lowerLeft: PdfPoint,
    val lowerRight: PdfPoint,
) {
    /** The smallest rectangle that holds the four corners. */
    fun bounds(): PdfRect {
        val xs = listOf(upperLeft.x, upperRight.x, lowerLeft.x, lowerRight.x)
        val ys = listOf(upperLeft.y, upperRight.y, lowerLeft.y, lowerRight.y)
        return PdfRect(xs.min(), ys.min(), xs.max(), ys.max())
    }
}

/**
 * One annotation, as the app edits it. Geometry is in points from the top-left corner of [page].
 *
 * Which fields matter depends on [kind]: text markups use [quads]; ink uses [strokes]; polygons and polylines use [vertices]; a
 * line uses exactly two [vertices], its ends; shapes and ink use [borderWidth]; shapes may use [fill]; a free text uses
 * [fontSize]. The others are ignored when written and read back as their defaults.
 *
 * [id] is the number of the annotation's PDF object. It is 0 for an annotation that has not been written yet, and it does not
 * change when the file is saved.
 */
data class PdfAnnotation(
    val id: Int,
    val page: Int,
    val kind: AnnotationKind,
    val rect: PdfRect,
    val color: PdfColor = PdfColor.BLACK,
    val opacity: Float = 1f,
    val borderWidth: Float = DEFAULT_BORDER_WIDTH,
    val fill: PdfColor? = null,
    val contents: String = "",
    val quads: List<PdfQuad> = emptyList(),
    val strokes: List<List<PdfPoint>> = emptyList(),
    val vertices: List<PdfPoint> = emptyList(),
    val lineEnding: PdfLineEnding = PdfLineEnding.NONE,
    val fontSize: Float = DEFAULT_FONT_SIZE,
    /**
     * The picture of an image stamp, or null. Written when the stamp is created; a stamp read back from a file has none, and one
     * placed in an earlier session keeps its picture in the file but not in memory.
     */
    val image: PdfImage? = null,
) {
    init {
        require(page >= 0) { "A page is not negative" }
        require(opacity in 0f..1f) { "An opacity is between 0 and 1" }
        require(borderWidth >= 0f) { "A border is not negative" }
        require(fontSize >= 0f) { "A font size is not negative" }
    }

    /** The same annotation with another object number, as it is after it has been written again. */
    fun withId(newId: Int): PdfAnnotation = copy(id = newId)

    /** The same annotation moved by ([dx], [dy]) points, in every place its geometry is measured. */
    fun movedBy(dx: Float, dy: Float): PdfAnnotation = copy(
        rect = PdfRect(rect.left + dx, rect.top + dy, rect.right + dx, rect.bottom + dy),
        quads = quads.map { q -> q.translated(dx, dy) },
        strokes = strokes.map { stroke -> stroke.map { it.translated(dx, dy) } },
        vertices = vertices.map { it.translated(dx, dy) },
    )

    companion object {
        /** The border a new shape or ink stroke gets, in points: a thin line that prints as well as it shows. */
        const val DEFAULT_BORDER_WIDTH: Float = 1.5f

        /** The font size of a new text box, in points. */
        const val DEFAULT_FONT_SIZE: Float = 12f
    }
}

/**
 * A picture for an image stamp: JPEG bytes, and the width over the height of the picture. It compares by identity, so a
 * history of changes holds one copy of the bytes however many steps refer to it.
 */
class PdfImage(val jpeg: ByteArray, val aspect: Float) {
    init {
        require(jpeg.isNotEmpty()) { "A picture has bytes" }
        require(aspect > 0f && aspect.isFinite()) { "A picture has a positive aspect" }
    }
}

private fun PdfPoint.translated(dx: Float, dy: Float): PdfPoint = PdfPoint(x + dx, y + dy)

private fun PdfQuad.translated(dx: Float, dy: Float): PdfQuad = PdfQuad(
    upperLeft.translated(dx, dy),
    upperRight.translated(dx, dy),
    lowerLeft.translated(dx, dy),
    lowerRight.translated(dx, dy),
)

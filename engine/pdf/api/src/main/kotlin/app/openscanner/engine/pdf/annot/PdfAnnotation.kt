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

    /** A hyperlink: a rectangle on the page that opens [PdfAnnotation.linkUri] or jumps to [PdfAnnotation.linkPage] (FR-ANN-013). */
    LINK(1),

    /** A file attached to the page; a voice comment is one, with its audio in [PdfAnnotation.attachment] (FR-ANN-010). */
    FILE_ATTACHMENT(17),
    ;

    /** True for the kinds that mark up text: their geometry is quads, not a shape. */
    val isTextMarkup: Boolean get() = this == HIGHLIGHT || this == UNDERLINE || this == SQUIGGLY || this == STRIKE_OUT

    /**
     * True for the kinds drawn with a border line: the shapes, lines and ink. Only these carry [PdfAnnotation.borderWidth] and
     * [PdfAnnotation.dashed] into the file (FR-ANN-007).
     */
    val hasBorder: Boolean
        get() = this == RECTANGLE || this == ELLIPSE || this == POLYGON || this == POLYLINE || this == LINE || this == INK

    companion object {
        /** The kind for a MuPDF subtype number, or null for a subtype the app does not write (links, stamps, widgets...). */
        fun fromPdfType(type: Int): AnnotationKind? = entries.firstOrNull { it.pdfType == type }
    }
}

/** How the end of a line is drawn. The pdf values are the ones the PDF specification names (FR-ANN-007). */
enum class PdfLineEnding(val pdfValue: Int) {
    NONE(0),
    SQUARE(1),
    CIRCLE(2),
    DIAMOND(3),
    OPEN_ARROW(4),
    CLOSED_ARROW(5),
    BUTT(6),
    SLASH(9),
    ;

    companion object {
        fun fromPdfValue(value: Int): PdfLineEnding = entries.firstOrNull { it.pdfValue == value } ?: NONE
    }
}

/**
 * The review state of a comment, as the PDF specification's Review state model names it (FR-ANN-009). [NONE] is the state of an
 * ordinary annotation that nobody has reviewed.
 */
enum class ReviewStatus(val pdfState: String) {
    NONE("None"),
    ACCEPTED("Accepted"),
    REJECTED("Rejected"),
    CANCELLED("Cancelled"),
    COMPLETED("Completed"),
    ;

    companion object {
        /** The status for a /State name, or [NONE] for a name the review model does not use. */
        fun fromPdfState(state: String): ReviewStatus = entries.firstOrNull { it.pdfState == state } ?: NONE
    }
}

/**
 * A file carried by a [AnnotationKind.FILE_ATTACHMENT]: its name, its media type and its bytes.
 *
 * An attachment made in the app holds its bytes. One read from a file is [deferred]: listing a page reads only its name and type, and
 * the bytes (a voice comment's audio, often megabytes) are read from the document the first time [bytes] is asked for, so drawing a
 * page with five voice comments no longer copies all their audio into the heap (R05-017, R06b-010). A caller on a coroutine prefers
 * [PdfAnnotationDocument.attachmentBytes], which reads them without blocking its thread.
 */
class PdfAttachment private constructor(
    val name: String,
    val mimeType: String,
    loaded: ByteArray?,
    private val loader: (() -> ByteArray?)?,
) {
    /** An attachment that holds its [bytes]. */
    constructor(name: String, mimeType: String, bytes: ByteArray) : this(name, mimeType, bytes, null) {
        require(bytes.isNotEmpty()) { "An attachment has bytes" }
    }

    init {
        require(name.isNotBlank()) { "An attachment has a name" }
    }

    @Volatile
    private var held: ByteArray? = loaded

    /**
     * The file's bytes. A [deferred] attachment reads them on first use and keeps them; it gives an empty array when they cannot be
     * read (the document was closed, or the file holds none), and tries again on the next use.
     */
    val bytes: ByteArray
        get() {
            held?.let { return it }
            synchronized(this) {
                held?.let { return it }
                val read = runCatching { loader?.invoke() }.getOrNull()
                if (read == null || read.isEmpty()) return ByteArray(0)
                held = read
                return read
            }
        }

    /** True when [bytes] are in memory, so asking for them reads nothing. */
    val isLoaded: Boolean get() = held != null

    companion object {
        /** An attachment whose bytes [load] reads when they are first asked for; [load] gives null when they cannot be read. */
        fun deferred(name: String, mimeType: String, load: () -> ByteArray?): PdfAttachment = PdfAttachment(name, mimeType, null, load)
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
 * line uses exactly two [vertices], its ends; shapes, lines and ink use [borderWidth] and [dashed]; shapes may use [fill]; a
 * free text uses [fontSize]. The others are ignored when written and read back as their defaults.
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
    /** The end where a line starts; [lineEnding] is the end where it finishes (FR-ANN-007). */
    val lineStart: PdfLineEnding = PdfLineEnding.NONE,
    /** True for a cloud: the rectangle, ellipse or polygon border is drawn as scalloped arcs (the /BE cloudy effect). */
    val cloudy: Boolean = false,
    /** The points of a callout's leader line, from the knee to the pointer; empty for a text box that is not a callout. */
    val callout: List<PdfPoint> = emptyList(),
    /** The name of the person who made the annotation (/T), shown in the list and coloured per reviewer (FR-ANN-009). */
    val author: String = "",
    /** The object number of the annotation this one replies to (/IRT), or 0 for a top-level comment. */
    val inReplyTo: Int = 0,
    /** The review status of the comment (/State in the Review model). */
    val status: ReviewStatus = ReviewStatus.NONE,
    /** The URI a [AnnotationKind.LINK] opens, or empty. */
    val linkUri: String = "",
    /** The zero-based page a [AnnotationKind.LINK] jumps to when it has no URI, or -1. */
    val linkPage: Int = -1,
    /** The name of a standard stamp (for example "Approved", the PDF specification's /Name set), or empty for a custom stamp. */
    val stampName: String = "",
    /** The file a [AnnotationKind.FILE_ATTACHMENT] carries, or null when the bytes are not loaded. */
    val attachment: PdfAttachment? = null,
    /**
     * True for a dashed border: the line of a shape, line or ink is drawn in dashes (a /BS border style of /D with the dash array
     * `[3 2]`). Only the kinds whose [AnnotationKind.hasBorder] is true carry it; for the others it is ignored (FR-ANN-007).
     */
    val dashed: Boolean = false,
) {
    init {
        require(page >= 0) { "A page is not negative" }
        require(opacity in 0f..1f) { "An opacity is between 0 and 1" }
        require(borderWidth >= 0f) { "A border is not negative" }
        require(fontSize >= 0f) { "A font size is not negative" }
        require(inReplyTo >= 0) { "A reply names an annotation object" }
        require(linkPage >= -1) { "A link page is -1 for none or a page index" }
        require(callout.isEmpty() || callout.size in 2..3) { "A callout leader has two or three points" }
    }

    /** True when this annotation is a reply to another comment rather than a comment of its own. */
    val isReply: Boolean get() = inReplyTo > 0

    /** The same annotation with another object number, as it is after it has been written again. */
    fun withId(newId: Int): PdfAnnotation = copy(id = newId)

    /** The same annotation moved by ([dx], [dy]) points, in every place its geometry is measured. */
    fun movedBy(dx: Float, dy: Float): PdfAnnotation = copy(
        rect = PdfRect(rect.left + dx, rect.top + dy, rect.right + dx, rect.bottom + dy),
        quads = quads.map { q -> q.translated(dx, dy) },
        strokes = strokes.map { stroke -> stroke.map { it.translated(dx, dy) } },
        vertices = vertices.map { it.translated(dx, dy) },
        callout = callout.map { it.translated(dx, dy) },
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

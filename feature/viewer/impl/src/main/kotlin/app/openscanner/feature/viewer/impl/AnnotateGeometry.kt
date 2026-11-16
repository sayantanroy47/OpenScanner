// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.viewer.PdfRect
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The geometry of annotations in points from a page's top-left corner (M3 3.3): the bounds a new annotation is given, what a
 * point touches (for selecting and erasing), and where a corner handle is. Pure, so every case is tested on the host.
 */
internal object AnnotateGeometry {
    /** A press this close to an annotation's edge still touches it, in points: a finger is wider than a line. */
    const val TOUCH_SLOP: Float = 8f

    /** Shapes and text boxes dragged smaller than this, in points, are a tap instead. */
    const val MIN_DRAG: Float = 4f

    /** The size a text box gets when it is placed with a tap, in points. */
    const val DEFAULT_TEXT_WIDTH: Float = 200f
    const val DEFAULT_TEXT_HEIGHT: Float = 56f

    /** The size of a sticky note's icon on the page, in points: the size the PDF engine stores a note's icon at, whatever is asked. */
    const val NOTE_SIZE: Float = 20f

    /** The smallest a resized shape or text box may become, in points. */
    const val MIN_SIZE: Float = 12f

    /** How far a new callout's pointer sits from its knee, in points. */
    const val CALLOUT_REACH: Float = 36f

    /**
     * The page point the drawn part of a page starts at: the crop's corner for a trimmed page, which is laid out from its content box, and
     * the page's own corner (zero) otherwise. A page point is drawn this far back from the frame's edge, and [pageHit] adds it back.
     */
    fun drawnOrigin(crop: PdfRect?): PdfPoint = PdfPoint(crop?.left ?: 0f, crop?.top ?: 0f)

    /** The middle of a page's drawn area, in the page's own points: where a tap at the middle of the page lands (A7b-003). */
    fun centreOf(width: Float, height: Float, crop: PdfRect?): PdfPoint {
        val origin = drawnOrigin(crop)
        return PdfPoint(origin.x + width / 2f, origin.y + height / 2f)
    }

    /** The rectangle with the two points at its corners, whichever way round they are. */
    fun normalized(a: PdfPoint, b: PdfPoint): PdfRect = PdfRect(
        left = min(a.x, b.x),
        top = min(a.y, b.y),
        right = max(a.x, b.x),
        bottom = max(a.y, b.y),
    )

    /** A square of [size] points whose top-left corner is [at]. */
    fun boxAt(at: PdfPoint, width: Float, height: Float): PdfRect = PdfRect(at.x, at.y, at.x + width, at.y + height)

    fun padded(rect: PdfRect, amount: Float): PdfRect =
        PdfRect(rect.left - amount, rect.top - amount, rect.right + amount, rect.bottom + amount)

    /** The bounds of everything an annotation draws, with room for its border (and an arrow's head). */
    fun boundsOf(annotation: PdfAnnotation): PdfRect {
        // A line's arrow head reaches past its ends; the rest of a stroke reaches only half its border.
        val allowance = if (annotation.kind == AnnotationKind.LINE) ARROW_ALLOWANCE else 0f
        val pad = annotation.borderWidth / 2f + allowance
        val points = when {
            annotation.quads.isNotEmpty() -> annotation.quads.flatMap { q ->
                listOf(q.upperLeft, q.upperRight, q.lowerLeft, q.lowerRight)
            }

            annotation.strokes.isNotEmpty() -> annotation.strokes.flatten()

            annotation.vertices.isNotEmpty() -> annotation.vertices

            else -> return annotation.rect
        }
        val pads = if (annotation.quads.isNotEmpty()) 0f else pad
        return padded(boundsOfPoints(points), pads)
    }

    /** The smallest rectangle holding [points]; an empty rectangle at the origin when there are none. */
    fun boundsOfPoints(points: List<PdfPoint>): PdfRect {
        if (points.isEmpty()) return PdfRect(0f, 0f, 0f, 0f)
        return PdfRect(
            left = points.minOf { it.x },
            top = points.minOf { it.y },
            right = points.maxOf { it.x },
            bottom = points.maxOf { it.y },
        )
    }

    /**
     * The leader line a new callout gets: from the knee at the box's lower-left corner to a pointer [CALLOUT_REACH] points below and
     * to the left of it. The pointer's left end is kept at the page's edge. When [pageHeight] is known and the foot would fall below
     * the page, the pointer rises above the knee instead, so the foot stays on the page. The person can move the box; the leader
     * follows the knee when the box is written again.
     */
    fun defaultCallout(rect: PdfRect, pageHeight: Float? = null): List<PdfPoint> {
        val knee = PdfPoint(rect.left, rect.bottom)
        val below = rect.bottom + CALLOUT_REACH
        val footY = if (pageHeight != null && below > pageHeight) max(0f, rect.bottom - CALLOUT_REACH) else below
        val pointer = PdfPoint(max(0f, rect.left - CALLOUT_REACH), footY)
        return listOf(knee, pointer)
    }

    /** True when [point] touches [annotation], within [slop] points of its drawn outline or of its box. */
    fun touches(annotation: PdfAnnotation, point: PdfPoint, slop: Float = TOUCH_SLOP): Boolean {
        val stroke = annotation.borderWidth / 2f + slop
        return when (annotation.kind) {
            AnnotationKind.INK -> {
                annotation.strokes.any { polylineDistance(it, point, closed = false) <= stroke + annotation.borderWidth }
            }

            AnnotationKind.LINE -> {
                polylineDistance(annotation.vertices, point, closed = false) <= stroke + LINE_TOUCH
            }

            AnnotationKind.POLYLINE -> {
                polylineDistance(annotation.vertices, point, closed = false) <= stroke + LINE_TOUCH
            }

            AnnotationKind.POLYGON -> {
                polylineDistance(annotation.vertices, point, closed = true) <= stroke + LINE_TOUCH
            }

            AnnotationKind.ELLIPSE -> {
                withinEllipse(padded(annotation.rect, slop), point)
            }

            AnnotationKind.HIGHLIGHT, AnnotationKind.UNDERLINE, AnnotationKind.SQUIGGLY, AnnotationKind.STRIKE_OUT -> {
                annotation.quads.any { contains(padded(it.bounds(), slop), point) }
            }

            AnnotationKind.NOTE, AnnotationKind.FREE_TEXT, AnnotationKind.RECTANGLE, AnnotationKind.STAMP,
            AnnotationKind.LINK, AnnotationKind.FILE_ATTACHMENT,
            -> {
                contains(padded(annotation.rect, slop), point)
            }
        }
    }

    /** The annotation [point] touches, the one drawn on top (the last of [annotations]) when several do; null when none. */
    fun topmostAt(annotations: List<PdfAnnotation>, point: PdfPoint, slop: Float = TOUCH_SLOP): PdfAnnotation? =
        annotations.lastOrNull { touches(it, point, slop) }

    /** The handle at the bottom-right corner of [rect] that a resize is started from. */
    fun isOnResizeHandle(rect: PdfRect, point: PdfPoint, slop: Float = TOUCH_SLOP * 2f): Boolean =
        hypot(point.x - rect.right, point.y - rect.bottom) <= slop

    /** [rect] moved to a new bottom-right corner at [point], never smaller than [MIN_SIZE] in either direction. */
    fun resizedTo(rect: PdfRect, point: PdfPoint): PdfRect = PdfRect(
        left = rect.left,
        top = rect.top,
        right = max(point.x, rect.left + MIN_SIZE),
        bottom = max(point.y, rect.top + MIN_SIZE),
    )

    /** The distance from [point] to the nearest part of the polyline (or polygon when [closed]). */
    fun polylineDistance(points: List<PdfPoint>, point: PdfPoint, closed: Boolean): Float {
        if (points.isEmpty()) return Float.MAX_VALUE
        if (points.size == 1) return distance(points[0], point)
        var best = Float.MAX_VALUE
        for (i in 0 until points.size - 1) {
            best = min(best, segmentDistance(points[i], points[i + 1], point))
        }
        if (closed) best = min(best, segmentDistance(points.last(), points.first(), point))
        return best
    }

    fun segmentDistance(a: PdfPoint, b: PdfPoint, p: PdfPoint): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val lengthSquared = dx * dx + dy * dy
        if (lengthSquared == 0f) return distance(a, p)
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lengthSquared).coerceIn(0f, 1f)
        return distance(PdfPoint(a.x + t * dx, a.y + t * dy), p)
    }

    fun distance(a: PdfPoint, b: PdfPoint): Float = sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y))

    fun contains(rect: PdfRect, point: PdfPoint): Boolean =
        point.x >= rect.left && point.x <= rect.right && point.y >= rect.top && point.y <= rect.bottom

    private fun withinEllipse(rect: PdfRect, point: PdfPoint): Boolean {
        val rx = rect.width / 2f
        val ry = rect.height / 2f
        if (rx <= 0f || ry <= 0f) return false
        val dx = (point.x - (rect.left + rx)) / rx
        val dy = (point.y - (rect.top + ry)) / ry
        return dx * dx + dy * dy <= 1f
    }

    /** A line or arrow reaches a little past its ends, so its bounds carry room for the head. */
    private const val ARROW_ALLOWANCE: Float = 4f

    /** A line is touched within this many points of its drawn stroke on top of the slop. */
    private const val LINE_TOUCH: Float = 2f
}

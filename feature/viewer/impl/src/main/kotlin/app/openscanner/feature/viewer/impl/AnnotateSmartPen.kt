// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.PdfLineEnding
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.viewer.PdfRect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** The clean shapes the smart pen turns a rough stroke into (FR-ANN-008). */
internal enum class RecognisedKind { LINE, ARROW, RECTANGLE, ELLIPSE, STRIKE_THROUGH }

/**
 * A rough stroke recognised as a clean shape. [start] and [end] are the ends of a line, an arrow (whose [end] is the tip) or a
 * strike-through. A rectangle has its four [corners] (upper-left, upper-right, lower-right, lower-left); every kind has a [rect]
 * holding it.
 */
internal data class RecognisedShape(
    val kind: RecognisedKind,
    val rect: PdfRect,
    val start: PdfPoint? = null,
    val end: PdfPoint? = null,
    val corners: List<PdfPoint> = emptyList(),
)

/**
 * The smart pen (FR-ANN-008): a geometric recogniser with no model. A stroke is resampled to evenly spaced points, then tested
 * against each shape in turn, and the first that fits it is the answer. A stroke that fits none is left as it was drawn, so the
 * raw ink stays the record and undoing a recognition gives the rough stroke back.
 *
 * The tolerances are relative to the stroke's own size, so a small sketch and a page-wide one are judged alike. Nothing here
 * depends on the page or the screen; the caller maps the recognised shape to an annotation and keeps the raw points for undo.
 */
internal object SmartPen {
    /** Points the resampled stroke is reduced to. */
    const val SAMPLES: Int = 48

    /** A stroke shorter than this, in points, is a dot or a tap and is never recognised. */
    const val MIN_LENGTH: Float = 16f

    /** The smallest side of a recognised rectangle or the smallest diameter of an ellipse, in points. */
    const val MIN_SIZE: Float = 12f

    /**
     * The shape [stroke] is recognised as, or null when it fits none. [textRects] are the lines of text under the pen (in the page's
     * points); a horizontal stroke that runs through the middle of one is a strike-through rather than a line.
     */
    fun recognise(stroke: List<PdfPoint>, textRects: List<PdfRect> = emptyList()): RecognisedShape? {
        if (stroke.size < 3 || pathLength(stroke) < MIN_LENGTH) return null
        val path = resample(stroke, SAMPLES)
        // The box is the raw stroke's, so its sides are the extreme points the person drew, not a resampled approximation.
        val box = boxOf(stroke)
        val start = path.first()
        val end = path.last()
        val chord = distance(start, end)
        if (textRects.isNotEmpty()) strikeThrough(path, textRects)?.let { return it }
        val closed = chord <= CLOSED_FRACTION * distance(box.left, box.top, box.right, box.bottom)
        if (!closed) {
            if (isStraight(path, start, end)) {
                return RecognisedShape(RecognisedKind.LINE, boxOf(listOf(start, end)), start = start, end = end)
            }
            return arrow(path, start)
        }
        return rectangle(path, box) ?: ellipse(path, box)
    }

    /** A line, from [start] to the tip of the arrow. The tip is the point farthest from [start]; the stroke after it turns back. */
    private fun arrow(path: List<PdfPoint>, start: PdfPoint): RecognisedShape? {
        var tipIndex = 0
        var farthest = -1f
        for (index in path.indices) {
            val d = distance(path[index], start)
            if (d > farthest) {
                farthest = d
                tipIndex = index
            }
        }
        if (tipIndex < path.size * 0.3f || tipIndex > path.size * 0.85f) return null
        val tip = path[tipIndex]
        val shaft = path.subList(0, tipIndex + 1)
        val shaftLength = distance(start, tip)
        if (shaftLength < MIN_LENGTH || !isStraight(shaft, start, tip)) return null
        val wings = path.subList(tipIndex, path.size)
        val turnsBack = wings.maxOf { distance(it, tip) } <= 0.5f * shaftLength
        val wingsOffAxis = wings.maxOf { perpendicularDistance(it, start, tip) } >= 0.12f * shaftLength
        if (!turnsBack || !wingsOffAxis) return null
        return RecognisedShape(RecognisedKind.ARROW, boxOf(listOf(start, tip)), start = start, end = tip)
    }

    /** A box whose four sides the stroke follows and whose four corners it passes near. */
    private fun rectangle(path: List<PdfPoint>, box: PdfRect): RecognisedShape? {
        val width = box.right - box.left
        val height = box.bottom - box.top
        if (width < MIN_SIZE || height < MIN_SIZE) return null
        val tolerance = max(4f, 0.12f * min(width, height))
        if (path.any { perimeterDistance(it, box) > tolerance }) return null
        val corners = listOf(
            PdfPoint(box.left, box.top),
            PdfPoint(box.right, box.top),
            PdfPoint(box.right, box.bottom),
            PdfPoint(box.left, box.bottom),
        )
        val cornerReach = 0.25f * min(width, height)
        if (corners.any { corner -> path.none { distance(it, corner) <= cornerReach } }) return null
        return RecognisedShape(RecognisedKind.RECTANGLE, box, corners = corners)
    }

    /** An ellipse inscribed in the box: every point at about the radius, and the stroke runs round all four quadrants. */
    private fun ellipse(path: List<PdfPoint>, box: PdfRect): RecognisedShape? {
        val radiusX = (box.right - box.left) / 2f
        val radiusY = (box.bottom - box.top) / 2f
        if (radiusX < MIN_SIZE / 2f || radiusY < MIN_SIZE / 2f) return null
        val cx = box.left + radiusX
        val cy = box.top + radiusY
        val radii = path.map { p ->
            val dx = (p.x - cx) / radiusX
            val dy = (p.y - cy) / radiusY
            sqrt(dx * dx + dy * dy)
        }
        val mean = radii.average().toFloat()
        val worst = radii.maxOf { abs(it - 1f) }
        if (abs(mean - 1f) > ELLIPSE_MEAN_TOLERANCE || worst > ELLIPSE_WORST_TOLERANCE) return null
        val quadrants = path.map { p -> (if (p.x >= cx) 1 else 0) + (if (p.y >= cy) 2 else 0) }.toSet()
        if (quadrants.size < 4) return null
        return RecognisedShape(RecognisedKind.ELLIPSE, box)
    }

    /** A straight, near-horizontal stroke through the middle band of a line of text it mostly covers. */
    private fun strikeThrough(path: List<PdfPoint>, textRects: List<PdfRect>): RecognisedShape? {
        val start = path.first()
        val end = path.last()
        val run = abs(end.x - start.x)
        if (run < MIN_LENGTH || abs(end.y - start.y) > 0.2f * run || !isStraight(path, start, end)) return null
        val y = (start.y + end.y) / 2f
        val left = min(start.x, end.x)
        val right = max(start.x, end.x)
        val text = textRects.firstOrNull { line ->
            val height = line.bottom - line.top
            val inMiddle = y >= line.top + 0.3f * height && y <= line.top + 0.7f * height
            val covered = min(right, line.right) - max(left, line.left)
            inMiddle && covered >= 0.6f * run
        } ?: return null
        return RecognisedShape(RecognisedKind.STRIKE_THROUGH, text, start = start, end = end)
    }

    /** True when every point of [points] lies within a few points of the line from [start] to [end]. */
    private fun isStraight(points: List<PdfPoint>, start: PdfPoint, end: PdfPoint): Boolean {
        val chord = distance(start, end)
        if (chord < MIN_LENGTH) return false
        val tolerance = max(3f, 0.05f * chord)
        return points.all { perpendicularDistance(it, start, end) <= tolerance }
    }

    /**
     * The annotation a recognised [shape] is written as, in the stroke's [color], [opacity] and [width]: a line or an arrow (an open
     * arrow at its tip), a rectangle or an ellipse. A strike-through is not written from a stroke alone (it marks text, which the
     * caller chooses), so it has no annotation here and null is returned.
     */
    fun annotationFor(
        shape: RecognisedShape,
        page: Int,
        color: PdfColor,
        opacity: Float,
        width: Float,
    ): PdfAnnotation? {
        val pad = width / 2f + 4f
        return when (shape.kind) {
            RecognisedKind.LINE, RecognisedKind.ARROW -> {
                val start = shape.start ?: return null
                val end = shape.end ?: return null
                PdfAnnotation(
                    id = 0,
                    page = page,
                    kind = AnnotationKind.LINE,
                    rect = padded(shape.rect, pad),
                    color = color,
                    opacity = opacity,
                    borderWidth = width,
                    vertices = listOf(start, end),
                    lineEnding = if (shape.kind == RecognisedKind.ARROW) PdfLineEnding.OPEN_ARROW else PdfLineEnding.NONE,
                )
            }

            RecognisedKind.RECTANGLE -> {
                PdfAnnotation(
                    id = 0,
                    page = page,
                    kind = AnnotationKind.RECTANGLE,
                    rect = shape.rect,
                    color = color,
                    opacity = opacity,
                    borderWidth = width,
                )
            }

            RecognisedKind.ELLIPSE -> {
                PdfAnnotation(
                    id = 0,
                    page = page,
                    kind = AnnotationKind.ELLIPSE,
                    rect = shape.rect,
                    color = color,
                    opacity = opacity,
                    borderWidth = width,
                )
            }

            RecognisedKind.STRIKE_THROUGH -> {
                null
            }
        }
    }

    private fun padded(rect: PdfRect, pad: Float): PdfRect =
        PdfRect(rect.left - pad, rect.top - pad, rect.right + pad, rect.bottom + pad)

    /** The stroke resampled to [count] points spaced evenly along its length, its first and last points kept. */
    internal fun resample(stroke: List<PdfPoint>, count: Int): List<PdfPoint> {
        val total = pathLength(stroke)
        if (total <= 0f || count < 2) return listOf(stroke.first(), stroke.last())
        val step = total / (count - 1)
        val out = ArrayList<PdfPoint>(count)
        out += stroke.first()
        var accumulated = 0f
        var previous = stroke.first()
        for (index in 1 until stroke.size) {
            val current = stroke[index]
            var remaining = distance(previous, current)
            while (accumulated + remaining >= step && remaining > 0f && out.size < count - 1) {
                val t = (step - accumulated) / remaining
                val point = PdfPoint(
                    previous.x + t * (current.x - previous.x),
                    previous.y + t * (current.y - previous.y),
                )
                out += point
                previous = point
                remaining = distance(previous, current)
                accumulated = 0f
            }
            accumulated += remaining
            previous = current
        }
        if (out.last() != stroke.last()) out += stroke.last()
        return out
    }

    internal fun pathLength(points: List<PdfPoint>): Float {
        var total = 0f
        for (index in 1 until points.size) total += distance(points[index - 1], points[index])
        return total
    }

    /** The smallest distance from [point] to any of the four sides of [box]. */
    private fun perimeterDistance(point: PdfPoint, box: PdfRect): Float {
        val corners = listOf(
            PdfPoint(box.left, box.top),
            PdfPoint(box.right, box.top),
            PdfPoint(box.right, box.bottom),
            PdfPoint(box.left, box.bottom),
        )
        return corners.indices.minOf { index ->
            segmentDistance(point, corners[index], corners[(index + 1) % corners.size])
        }
    }

    /** The distance from [point] to the segment from [a] to [b]. */
    private fun segmentDistance(point: PdfPoint, a: PdfPoint, b: PdfPoint): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val lengthSquared = dx * dx + dy * dy
        if (lengthSquared == 0f) return distance(point, a)
        val t = (((point.x - a.x) * dx + (point.y - a.y) * dy) / lengthSquared).coerceIn(0f, 1f)
        return distance(point, PdfPoint(a.x + t * dx, a.y + t * dy))
    }

    /** The distance from [point] to the infinite line through [a] and [b]. */
    private fun perpendicularDistance(point: PdfPoint, a: PdfPoint, b: PdfPoint): Float {
        val chord = distance(a, b)
        if (chord == 0f) return distance(point, a)
        return abs((b.x - a.x) * (a.y - point.y) - (a.x - point.x) * (b.y - a.y)) / chord
    }

    private fun distance(a: PdfPoint, b: PdfPoint): Float = distance(a.x, a.y, b.x, b.y)

    private fun distance(ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = ax - bx
        val dy = ay - by
        return sqrt(dx * dx + dy * dy)
    }

    private fun boxOf(points: List<PdfPoint>): PdfRect = PdfRect(
        left = points.minOf { it.x },
        top = points.minOf { it.y },
        right = points.maxOf { it.x },
        bottom = points.maxOf { it.y },
    )

    /** A closed stroke ends within this fraction of its box's diagonal from where it began. */
    private const val CLOSED_FRACTION: Float = 0.25f

    private const val ELLIPSE_MEAN_TOLERANCE: Float = 0.12f
    private const val ELLIPSE_WORST_TOLERANCE: Float = 0.35f
}

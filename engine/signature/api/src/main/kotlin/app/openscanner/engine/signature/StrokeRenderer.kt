// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.signature

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** One sample of a pen: where it was, how hard it pressed (0 to 1) and when, in milliseconds from the stroke's start. */
data class StrokePoint(
    val x: Float,
    val y: Float,
    val pressure: Float = DEFAULT_PRESSURE,
    val timeMs: Long = 0L,
) {
    init {
        require(x.isFinite() && y.isFinite()) { "A pen position is a finite point" }
        require(pressure in 0f..1f) { "Pressure is 0 to 1, got $pressure" }
    }

    private companion object {
        const val DEFAULT_PRESSURE = 0.5f
    }
}

/** A pen stroke: the samples from pen-down to pen-up, in order. */
class InkStroke(val points: List<StrokePoint>) {
    init {
        require(points.isNotEmpty()) { "A stroke has at least one point" }
    }
}

/**
 * How a drawn signature looks: the ink colour (0xRRGGBB), the width of the pen and the transparent margin kept around the ink.
 *
 * The width follows the pressure (a hard press is about one and a half times a light one) and thins a little when the pen moves
 * fast, the way a real pen does, so the stroke swells and tapers instead of being one even line.
 */
data class StrokeStyle(
    val colour: Int = DEFAULT_INK,
    val baseWidthPx: Float = DEFAULT_BASE_WIDTH_PX,
    val marginPx: Int = SignatureBitmap.DEFAULT_MARGIN_PX,
) {
    init {
        require(colour in 0..SignatureBitmap.RGB_MASK) { "A colour is 0xRRGGBB" }
        require(baseWidthPx > 0f) { "The pen has a width" }
        require(marginPx >= 0) { "A margin is not negative" }
    }

    companion object {
        /** A deep blue-black, the colour of a pen on paper. */
        const val DEFAULT_INK: Int = 0x1B2A4A
        const val DEFAULT_BASE_WIDTH_PX: Float = 5f
    }
}

/**
 * Draws pen strokes into a [SignatureBitmap] with smooth, pressure-sensitive edges (M3 3.4, FR-SIG-001: "draw, smoothing,
 * pressure").
 *
 * Each stroke is smoothed with quadratic curves through the midpoints of the samples, so a wobbly hand reads as a line and
 * the stroke passes through the samples it can. The curve is sampled finely, each sample is a disc of the pen's width, and the
 * disc's edge is anti-aliased. Overlapping discs keep the strongest coverage, so ink does not darken where a stroke crosses itself.
 */
object StrokeRenderer {
    /** The smallest pen, in pixels, so a light tap still leaves a visible mark. */
    private const val MIN_WIDTH_PX = 1.2f

    /** How far the width follows the target each sample, to avoid jitter. */
    private const val WIDTH_FOLLOW = 0.35f

    /** The longest a sampled piece of curve may be, in pixels; short pieces keep the curve smooth at any speed. */
    private const val MAX_SAMPLE_GAP_PX = 1.5f

    /**
     * Draws [strokes] in [style]. [scale] draws the same stroke larger: positions, the pen's width, the margin and the speed that thins
     * the pen all grow together, so the picture has the same shape at any scale. A signature drawn at 3 is about 300 dpi when it is
     * placed at its default width, where drawn at 1 it would be about 108 dpi and soft when printed (A12c-030).
     */
    fun render(strokes: List<InkStroke>, style: StrokeStyle = StrokeStyle(), scale: Float = 1f): SignatureBitmap? {
        require(scale.isFinite() && scale > 0f) { "A scale is a positive number" }
        if (strokes.isEmpty()) return null
        val sized = if (scale == 1f) {
            style
        } else {
            style.copy(baseWidthPx = style.baseWidthPx * scale, marginPx = (style.marginPx * scale).roundToInt())
        }
        val samples = strokes.flatMap { smooth(it, sized, scale) }
        if (samples.isEmpty()) return null

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (s in samples) {
            val r = s.width / 2f
            minX = min(minX, s.x - r)
            minY = min(minY, s.y - r)
            maxX = max(maxX, s.x + r)
            maxY = max(maxY, s.y + r)
        }
        // The canvas holds the margin as well as the ink: cropToInk can keep no more border than the canvas has, and the shapes keep the
        // whole margin, so a canvas cut at the ink would leave the picture's box smaller than the shapes' (A12a-011).
        val pad = sized.marginPx + 1
        val originX = floor(minX).toInt() - pad
        val originY = floor(minY).toInt() - pad
        val width = ceil(maxX).toInt() - originX + pad
        val height = ceil(maxY).toInt() - originY + pad
        val coverage = IntArray(width * height)

        for (s in samples) {
            stamp(coverage, width, height, s.x - originX, s.y - originY, s.width / 2f)
        }
        val colour = style.colour
        val argb = IntArray(coverage.size) { i ->
            val a = coverage[i]
            if (a == 0) 0 else (a shl SignatureBitmap.ALPHA_SHIFT) or colour
        }
        return SignatureBitmap(width, height, argb).cropToInk(marginPx = sized.marginPx, minAlpha = 1)
    }

    /**
     * The drawn strokes as filled shapes (A12a-011), so a signature can be written into a PDF as vector paths instead of a picture. The
     * box is the ink plus the margin [render] keeps around it, in the stroke's units, so the shapes cover the same box the picture is cut
     * to. Each shape is a quad along one stretch of the pen's path, a wedge on the outer side of each bend, or a square for a dot. Every
     * shape winds the same way, so filling them with the non-zero rule gives the union of the pen's marks, as [render] draws them.
     *
     * The coordinates are in the unit square of the box: x runs 0 to 1 across it and y 0 to 1 down, from its top-left corner. Null when
     * nothing was drawn.
     */
    fun shapes(strokes: List<InkStroke>, style: StrokeStyle = StrokeStyle()): InkShapes? {
        val polygons = ArrayList<FloatArray>()
        for (stroke in strokes) {
            val path = smooth(stroke, style, scale = 1f)
            if (path.size == 1) {
                val dot = path[0]
                val r = dot.width / 2f
                polygons += sameWinding(
                    floatArrayOf(dot.x - r, dot.y - r, dot.x + r, dot.y - r, dot.x + r, dot.y + r, dot.x - r, dot.y + r),
                )
                continue
            }
            for (i in 0 until path.size - 1) {
                val a = path[i]
                val b = path[i + 1]
                val length = hypot(b.x - a.x, b.y - a.y)
                if (length <= 0f) continue
                val nx = -(b.y - a.y) / length
                val ny = (b.x - a.x) / length
                // Each quad runs a little past the samples it joins, into its neighbours, so neighbouring quads overlap rather than
                // abut: where two abutting quads meet, the anti-aliased edges of both fall short and a seam shows in the PDF.
                val ux = (b.x - a.x) / length
                val uy = (b.y - a.y) / length
                val lead = if (i > 0) SEAM_OVERLAP_PX else 0f
                val trail = if (i < path.size - 2) SEAM_OVERLAP_PX else 0f
                val ax = a.x - ux * lead
                val ay = a.y - uy * lead
                val bx = b.x + ux * trail
                val by = b.y + uy * trail
                val ra = a.width / 2f
                val rb = b.width / 2f
                polygons += sameWinding(
                    floatArrayOf(
                        ax + nx * ra, ay + ny * ra,
                        bx + nx * rb, by + ny * rb,
                        bx - nx * rb, by - ny * rb,
                        ax - nx * ra, ay - ny * ra,
                    ),
                )
            }
            // At each sample where the path bends, the quads on the outer side of the bend leave a wedge open. The wedge is the short arc
            // between the two normals on that side, filled by a triangle from the sample's centre.
            for (i in 1 until path.size - 1) {
                val before = path[i - 1]
                val p = path[i]
                val after = path[i + 1]
                val d1x = p.x - before.x
                val d1y = p.y - before.y
                val d2x = after.x - p.x
                val d2y = after.y - p.y
                val l1 = hypot(d1x, d1y)
                val l2 = hypot(d2x, d2y)
                if (l1 <= 0f || l2 <= 0f) continue
                val turn = (d1x * d2y - d1y * d2x) / (l1 * l2)
                if (abs(turn) < JOINT_MIN_SINE) continue
                // A left turn (positive) opens the wedge on the right of the path, and the other way round.
                val side = if (turn > 0f) -1f else 1f
                val r = p.width / 2f
                polygons += sameWinding(
                    floatArrayOf(
                        p.x, p.y,
                        p.x + side * (-d1y / l1) * r, p.y + side * (d1x / l1) * r,
                        p.x + side * (-d2y / l2) * r, p.y + side * (d2x / l2) * r,
                    ),
                )
            }
        }
        if (polygons.isEmpty()) return null

        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (poly in polygons) {
            for (i in poly.indices step 2) {
                minX = min(minX, poly[i])
                maxX = max(maxX, poly[i])
                minY = min(minY, poly[i + 1])
                maxY = max(maxY, poly[i + 1])
            }
        }
        val margin = style.marginPx.toFloat()
        val left = minX - margin
        val top = minY - margin
        val width = maxX - minX + 2f * margin
        val height = maxY - minY + 2f * margin
        if (!(width > 0f && height > 0f)) return null
        val unit = polygons.map { poly ->
            FloatArray(poly.size) { i ->
                if (i % 2 == 0) {
                    ((poly[i] - left) / width).coerceIn(0f, 1f)
                } else {
                    ((poly[i] - top) / height).coerceIn(0f, 1f)
                }
            }
        }
        return InkShapes(colour = style.colour, polygons = unit)
    }

    /** The polygon's points in an order whose signed area is not positive, so every shape of [shapes] winds the same way. */
    private fun sameWinding(points: FloatArray): FloatArray {
        val n = points.size / 2
        var twiceArea = 0f
        for (i in 0 until n) {
            val j = (i + 1) % n
            twiceArea += points[2 * i] * points[2 * j + 1] - points[2 * j] * points[2 * i + 1]
        }
        if (twiceArea <= 0f) return points
        val reversed = FloatArray(points.size)
        for (i in 0 until n) {
            reversed[2 * i] = points[2 * (n - 1 - i)]
            reversed[2 * i + 1] = points[2 * (n - 1 - i) + 1]
        }
        return reversed
    }

    /** One sampled point of a stroke's outline: where the smoothed line passes, and the width the pen has there, in the stroke's units. */
    data class PenSample(val x: Float, val y: Float, val width: Float)

    /**
     * The smoothed centre line of [stroke] with the pen's width at each sample, the same curve and widths [render] draws the saved mark
     * from (pressure, speed and taper included). A drawn pad uses it so the preview matches the saved signature (A12-007). Units are those of
     * the stroke's points; a single point is one sample.
     */
    fun outline(stroke: InkStroke, style: StrokeStyle = StrokeStyle()): List<PenSample> =
        smooth(stroke, style, scale = 1f).map { PenSample(it.x, it.y, it.width) }

    /** One sampled point of a stroke, with the width the pen has there. */
    private class Sample(val x: Float, val y: Float, val width: Float)

    /**
     * The curve through a stroke, sampled. A single point is a dot; two points are a line; three or more are a chain of quadratic
     * curves whose control points are the samples and whose joints are the midpoints between them.
     */
    private fun smooth(stroke: InkStroke, style: StrokeStyle, scale: Float): List<Sample> {
        val minWidth = MIN_WIDTH_PX * scale
        val speedCap = SPEED_CAP * scale
        val points = dedupe(
            if (scale == 1f) stroke.points else stroke.points.map { StrokePoint(it.x * scale, it.y * scale, it.pressure, it.timeMs) },
        )
        val out = ArrayList<Sample>()
        var width = targetWidth(points.first(), null, style.baseWidthPx, minWidth, speedCap)
        if (points.size == 1) {
            out.add(Sample(points[0].x, points[0].y, width))
            return out
        }
        // Joints: the start, the midpoints between samples and the end. Each curve runs from one joint to the next, bending
        // towards the sample between them.
        val joints = ArrayList<Joint>()
        joints.add(Joint(points[0].x, points[0].y, points[0], points[0]))
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            joints.add(Joint((a.x + b.x) / 2f, (a.y + b.y) / 2f, a, b))
        }
        val last = points[points.size - 1]
        joints.add(Joint(last.x, last.y, last, last))

        for (i in 0 until joints.size - 1) {
            val from = joints[i]
            val to = joints[i + 1]
            // Samples are drawn along the curve; the control point is the sample the curve bends towards.
            val control = if (i == 0 || i == joints.size - 2) {
                // The first and last pieces are straight: the control sits on the line between the two joints.
                Joint((from.x + to.x) / 2f, (from.y + to.y) / 2f, from.before, to.after)
            } else {
                Joint(from.after.x, from.after.y, from.after, from.after)
            }
            val chord = hypot(to.x - from.x, to.y - from.y)
            val steps = max(1, ceil(chord / MAX_SAMPLE_GAP_PX).toInt())
            val speed = segmentSpeed(from.before, to.after)
            val target = targetWidth(from.after, speed, style.baseWidthPx, minWidth, speedCap)
            for (step in 0..steps) {
                val t = step.toFloat() / steps
                val inv = 1f - t
                val x = inv * inv * from.x + 2f * inv * t * control.x + t * t * to.x
                val y = inv * inv * from.y + 2f * inv * t * control.y + t * t * to.y
                if (step == 0 && out.isNotEmpty()) continue
                width += (target - width) * WIDTH_FOLLOW
                out.add(Sample(x, y, max(minWidth, width)))
            }
        }
        return taper(out, TAPER_LENGTH_PX * scale, minWidth)
    }

    /**
     * A real pen starts and ends lighter than it runs (A12-006): the first and last [lengthPx] of a stroke narrow towards [TAPER_START] of
     * the width they would have, so a stroke does not begin and end in a blunt square. A stroke shorter than two tapers tapers to its middle.
     * The taper length and start are not measured on recorded strokes yet: they are the first values, to be checked on the device pass.
     */
    private fun taper(samples: List<Sample>, lengthPx: Float, minWidth: Float): List<Sample> {
        if (samples.size < 2 || lengthPx <= 0f) return samples
        val along = FloatArray(samples.size)
        for (i in 1 until samples.size) {
            along[i] = along[i - 1] + hypot(samples[i].x - samples[i - 1].x, samples[i].y - samples[i - 1].y)
        }
        val total = along[samples.size - 1]
        return samples.mapIndexed { i, sample ->
            val nearestEnd = min(along[i], total - along[i])
            val ramp = min(1f, nearestEnd / lengthPx)
            val factor = TAPER_START + (1f - TAPER_START) * ramp
            Sample(sample.x, sample.y, max(minWidth, sample.width * factor))
        }
    }

    /** A joint of the smoothed path: its position, and the raw samples on either side of it. */
    private class Joint(val x: Float, val y: Float, val before: StrokePoint, val after: StrokePoint)

    /** Removes samples at the same place as the one before them, so no curve has zero length. */
    private fun dedupe(points: List<StrokePoint>): List<StrokePoint> {
        val out = ArrayList<StrokePoint>(points.size)
        for (p in points) {
            val previous = out.lastOrNull()
            if (previous != null && previous.x == p.x && previous.y == p.y) continue
            out.add(p)
        }
        return out
    }

    /** The pen's width for a sample: pressure sets it, and a fast movement thins it. */
    private fun targetWidth(point: StrokePoint, speed: Float?, base: Float, minWidth: Float, speedCap: Float): Float {
        val pressure = 0.5f + point.pressure
        val slowing = if (speed == null) 1f else 1f - SPEED_THINNING * min(speed, speedCap) / speedCap
        return max(minWidth, base * pressure * slowing)
    }

    /** The pen's speed between two samples, in pixels per millisecond, or null when the times are not known. */
    private fun segmentSpeed(a: StrokePoint, b: StrokePoint): Float? {
        val dt = b.timeMs - a.timeMs
        if (dt <= 0L) return null
        return hypot(b.x - a.x, b.y - a.y) / dt.toFloat()
    }

    /** Paints one disc of coverage: the anti-aliased edge is one pixel wide, and overlapping discs keep the larger coverage. */
    private fun stamp(coverage: IntArray, width: Int, height: Int, cx: Float, cy: Float, radius: Float) {
        val left = max(0, floor(cx - radius - 1f).toInt())
        val right = min(width - 1, ceil(cx + radius + 1f).toInt())
        val top = max(0, floor(cy - radius - 1f).toInt())
        val bottom = min(height - 1, ceil(cy + radius + 1f).toInt())
        for (y in top..bottom) {
            val dy = y + 0.5f - cy
            for (x in left..right) {
                val dx = x + 0.5f - cx
                val distance = sqrt(dx * dx + dy * dy)
                val cover = (radius + 0.5f - distance).coerceIn(0f, 1f)
                if (cover <= 0f) continue
                val value = (cover * ALPHA_MAX).toInt()
                val index = y * width + x
                if (value > coverage[index]) coverage[index] = value
            }
        }
    }

    private const val ALPHA_MAX = 255f

    /** The length of each end of a stroke that tapers, in pixels at scale 1, and the width an end starts or stops at (A12-006). */
    private const val TAPER_LENGTH_PX = 8f
    private const val TAPER_START = 0.6f

    /** The fraction of the width a fast pen loses at [SPEED_CAP] pixels per millisecond. */
    private const val SPEED_THINNING = 0.3f
    private const val SPEED_CAP = 2f

    /** A bend shallower than this (the sine of its turn) needs no wedge: the quads on either side already meet. */
    private const val JOINT_MIN_SINE = 0.005f

    /** How far each quad of [shapes] runs into the next, in the stroke's units, so that neighbouring quads share ink rather than a seam. */
    private const val SEAM_OVERLAP_PX = 0.5f
}

/**
 * A drawn signature as filled shapes in the unit square of its box, from [StrokeRenderer.shapes]: x runs 0 to 1 across the box and y 0 to
 * 1 down. Each polygon is a flat array of x and y pairs, with at least three points. [colour] is the ink, 0xRRGGBB.
 */
class InkShapes(val colour: Int, val polygons: List<FloatArray>) {
    init {
        require(colour in 0..SignatureBitmap.RGB_MASK) { "A colour is 0xRRGGBB" }
        require(polygons.all { it.size >= MIN_POINTS * 2 && it.size % 2 == 0 }) { "A shape has at least three points" }
    }

    private companion object {
        const val MIN_POINTS = 3
    }
}

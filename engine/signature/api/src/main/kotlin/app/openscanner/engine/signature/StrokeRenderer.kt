// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.signature

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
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

    fun render(strokes: List<InkStroke>, style: StrokeStyle = StrokeStyle()): SignatureBitmap? {
        if (strokes.isEmpty()) return null
        val samples = strokes.flatMap { smooth(it, style) }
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
        val originX = floor(minX).toInt() - 1
        val originY = floor(minY).toInt() - 1
        val width = ceil(maxX).toInt() - originX + 2
        val height = ceil(maxY).toInt() - originY + 2
        val coverage = IntArray(width * height)

        for (s in samples) {
            stamp(coverage, width, height, s.x - originX, s.y - originY, s.width / 2f)
        }
        val colour = style.colour
        val argb = IntArray(coverage.size) { i ->
            val a = coverage[i]
            if (a == 0) 0 else (a shl SignatureBitmap.ALPHA_SHIFT) or colour
        }
        return SignatureBitmap(width, height, argb).cropToInk(marginPx = style.marginPx, minAlpha = 1)
    }

    /** One sampled point of a stroke, with the width the pen has there. */
    private class Sample(val x: Float, val y: Float, val width: Float)

    /**
     * The curve through a stroke, sampled. A single point is a dot; two points are a line; three or more are a chain of quadratic
     * curves whose control points are the samples and whose joints are the midpoints between them.
     */
    private fun smooth(stroke: InkStroke, style: StrokeStyle): List<Sample> {
        val points = dedupe(stroke.points)
        val out = ArrayList<Sample>()
        var width = targetWidth(points.first(), null, style.baseWidthPx)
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
            val target = targetWidth(from.after, speed, style.baseWidthPx)
            for (step in 0..steps) {
                val t = step.toFloat() / steps
                val inv = 1f - t
                val x = inv * inv * from.x + 2f * inv * t * control.x + t * t * to.x
                val y = inv * inv * from.y + 2f * inv * t * control.y + t * t * to.y
                if (step == 0 && out.isNotEmpty()) continue
                width += (target - width) * WIDTH_FOLLOW
                out.add(Sample(x, y, max(MIN_WIDTH_PX, width)))
            }
        }
        return out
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
    private fun targetWidth(point: StrokePoint, speed: Float?, base: Float): Float {
        val pressure = 0.5f + point.pressure
        val slowing = if (speed == null) 1f else 1f - SPEED_THINNING * min(speed, SPEED_CAP) / SPEED_CAP
        return max(MIN_WIDTH_PX, base * pressure * slowing)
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

    /** The fraction of the width a fast pen loses at [SPEED_CAP] pixels per millisecond. */
    private const val SPEED_THINNING = 0.3f
    private const val SPEED_CAP = 2f
}

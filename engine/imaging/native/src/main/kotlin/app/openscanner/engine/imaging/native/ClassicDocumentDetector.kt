// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.native

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.engine.imaging.Detection
import app.openscanner.engine.imaging.DetectionSource
import app.openscanner.engine.imaging.DocumentDetector
import app.openscanner.engine.imaging.LumaImage
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The classic page detector (ARD 8, FR-CAP-002).
 *
 * It finds the page by **following its border**, not by fitting lines to a Hough accumulator. That
 * choice came from measurement rather than taste: a page's edge is one pixel wide and its gradient
 * direction is quantised by the pixels it crosses, so a Hough accumulator spreads a straight border
 * across several angle bins and its peak barely rises above the noise floor. Tracing the edge and
 * taking the four corners of the traced shape is what actually works, and it is what scanners did
 * before learned detectors existed.
 *
 * The algorithm:
 *
 * 1. **Gradients** - one Sobel pass, magnitude and direction.
 * 2. **Edge map** - non-maximum suppression along the gradient (Canny's first two stages), which turns
 *    a soft edge into a one-pixel line.
 * 3. **Components** - 8-connected labelling of the edge pixels.
 * 4. **Fit** - each component large enough to be a page border is reduced to its four extreme points,
 *    which are a page's corners: a corner is extreme along both diagonals, an edge midpoint along one.
 * 5. **Score** - the best quad by how page-like it is: edge coverage, area, corner angles, aspect.
 *
 * The cost is two linear passes plus a label pass, so it fits the 10-15 Hz budget (NFR-PERF-002). The
 * edge, label, gradient and fill-stack maps are reused between calls, so a running viewfinder does not allocate a
 * full plane for them per frame (the 2x downscale still allocates its output).
 */
class ClassicDocumentDetector(
    /** Frames larger than this are sampled down first; the quad is scale-invariant. */
    private val maxAnalysisEdge: Int = 640,
) : DocumentDetector {
    override val source: DetectionSource = DetectionSource.CLASSIC

    override val findsSeveral: Boolean get() = true

    /**
     * Reused between frames so a 15 Hz loop does not allocate. One instance serves the camera's analysis thread and the still
     * detection on another dispatcher, so the maps are only ever used inside [scoredQuads], which holds the lock.
     */
    private var scratchEdges: ByteArray = ByteArray(0)
    private var scratchLabels: IntArray = IntArray(0)
    private var scratchMagnitude: FloatArray = FloatArray(0)
    private var scratchDx: FloatArray = FloatArray(0)
    private var scratchDy: FloatArray = FloatArray(0)
    private var scratchStack: IntArray = IntArray(0)

    override suspend fun detect(frame: LumaImage): Detection {
        val startedAt = System.nanoTime()
        val scored = scoredQuads(frame, MIN_AREA_FRACTION) ?: return Detection.fullFrame()
        val elapsed = (System.nanoTime() - startedAt) / 1_000_000
        val winner = scored.maxByOrNull { it.score } ?: return Detection.fullFrame()
        return Detection(
            quad = winner.quad,
            confidence = winner.score,
            source = DetectionSource.CLASSIC,
            elapsedMillis = elapsed,
        )
    }

    /**
     * Every page in the frame (M1 1.18-01): each connected outline that fits a convincing quad, best first, with the ones that
     * lie on top of a better one dropped. A page may be smaller than for [detect] (a receipt among four on a table is a few
     * per cent of the picture), and at most [MAX_PAGES] are returned.
     */
    override suspend fun detectAll(frame: LumaImage): List<Detection> {
        val startedAt = System.nanoTime()
        val scored =
            scoredQuads(frame, MIN_AREA_FRACTION_MANY)?.filter { it.score >= Detection.DETECTION_CONFIDENCE_FLOOR }
                ?: return emptyList()
        val elapsed = (System.nanoTime() - startedAt) / 1_000_000
        val kept = ArrayList<ScoredQuad>()
        for (candidate in scored.sortedByDescending { it.score }) {
            if (kept.none { overlaps(it.quad, candidate.quad) }) kept += candidate
            if (kept.size == MAX_PAGES) break
        }
        return kept.map { Detection(it.quad, it.score, DetectionSource.CLASSIC, elapsed) }
    }

    /** True when two quads cover much of the same picture: the smaller one is more than a third inside the other's box. */
    private fun overlaps(a: Quad, b: Quad): Boolean {
        fun box(q: Quad) = floatArrayOf(
            q.points.minOf { it.x }, q.points.minOf { it.y }, q.points.maxOf { it.x }, q.points.maxOf { it.y },
        )
        val x = box(a)
        val y = box(b)
        val w = min(x[2], y[2]) - max(x[0], y[0])
        val h = min(x[3], y[3]) - max(x[1], y[1])
        if (w <= 0f || h <= 0f) return false
        val smaller = min((x[2] - x[0]) * (x[3] - x[1]), (y[2] - y[0]) * (y[3] - y[1]))
        return smaller > 0f && w * h / smaller > OVERLAP_SHARE
    }

    /** The quads the frame's outlines fit, scored; null when the frame has no outlines worth looking at. */
    @Synchronized
    private fun scoredQuads(frame: LumaImage, minArea: Float): List<ScoredQuad>? {
        val sampled = frame.downscaledTo(maxAnalysisEdge)
        val width = sampled.width
        val height = sampled.height
        if (width < MIN_FRAME_EDGE || height < MIN_FRAME_EDGE) return null

        ensureScratch(width * height)
        val gradient = GradientField.of(sampled, scratchMagnitude, scratchDx, scratchDy)
        if (gradient.peak <= 1f) return null

        val edgeCount = gradient.buildEdgeMap(scratchEdges)
        // A frame with almost no edges is a blank wall or a lens cap, and a frame with edges
        // everywhere is noise: neither has a page in it.
        val edgeFraction = edgeCount.toFloat() / (width * height)
        if (edgeFraction < MIN_EDGE_FRACTION || edgeFraction > MAX_EDGE_FRACTION) return null

        val minimumSize = minComponentSize(width, height)
        // Specks below the page-border floor are labelled but not kept, so text and table grain cannot use up the cap.
        val components =
            labelComponents(scratchEdges, scratchLabels, width, height, minSize = minimumSize, stack = scratchStack)
        val found = ArrayList<ScoredQuad>()
        components.forEach { component ->
            val quad = gradient.fitQuadTo(component, width, height) ?: return@forEach
            val normalised = quad.normalisedTo(width, height) ?: return@forEach
            val score = scoreQuad(normalised, gradient, width, height, minArea)
            if (score > 0f) found += ScoredQuad(normalised, score)
        }
        return found
    }

    private fun ensureScratch(size: Int) {
        if (scratchEdges.size < size) {
            scratchEdges = ByteArray(size)
        } else {
            java.util.Arrays.fill(scratchEdges, 0, size, 0)
        }
        if (scratchLabels.size < size) {
            scratchLabels = IntArray(size)
        } else {
            java.util.Arrays.fill(scratchLabels, 0, size, 0)
        }
        // The gradient planes are cleared by GradientField.of, and the stack is written before it is read.
        if (scratchMagnitude.size < size) scratchMagnitude = FloatArray(size)
        if (scratchDx.size < size) scratchDx = FloatArray(size)
        if (scratchDy.size < size) scratchDy = FloatArray(size)
        if (scratchStack.size < size) scratchStack = IntArray(size)
    }

    /**
     * How page-like a rectangle is.
     *
     * Four terms, each of which rejects a shape the others accept:
     *
     * - **edge coverage**: the fraction of the quad's perimeter that lies on a real edge, which a page
     *   has and an arbitrary rectangle does not;
     * - **area**: a page occupies a good part of the frame, so a tiny rectangle is almost never it;
     * - **corner angles**: a page's corners are near 90 degrees, which rejects a trapezoid assembled
     *   from unrelated edges;
     * - **aspect ratio**: a page is between roughly 1:3 and 3:1, which rejects a sliver.
     */
    internal fun scoreQuad(
        quad: Quad,
        gradient: GradientField,
        width: Int,
        height: Int,
        minArea: Float = MIN_AREA_FRACTION,
    ): Float {
        val coverage = gradient.supportAlong(quad, width, height)
        if (coverage < MIN_EDGE_SUPPORT) return 0f

        val area = polygonArea(quad)
        if (area < minArea) return 0f

        // Angles and the aspect are measured on the picture's own pixels. The quad is in normalised units, where x is
        // divided by the width and y by the height, so on a frame that is not square a right angle is no longer one and
        // a page's shape is stretched.
        val pixels = quad.scaledTo(width, height)
        val cornerScore = pixels.corners()
            .map { (corner, previous, next) -> cornerAngleScore(corner, previous, next) }
            .average()
            .toFloat()
        if (cornerScore < MIN_CORNER_SCORE) return 0f

        val aspect = pixels.approximateAspectRatio()
        if (aspect < MIN_ASPECT || aspect > MAX_ASPECT) return 0f

        // Weighted so edge coverage dominates: it is the term that identifies the page.
        return (
            EDGE_WEIGHT * coverage +
                AREA_WEIGHT * min(1f, area / COMFORTABLE_AREA) +
                CORNER_WEIGHT * cornerScore +
                ASPECT_WEIGHT * aspectScore(aspect)
        ) / (EDGE_WEIGHT + AREA_WEIGHT + CORNER_WEIGHT + ASPECT_WEIGHT)
    }

    /** 1 when the corner is a right angle, 0 at 45 degrees or worse. */
    private fun cornerAngleScore(corner: Point, previous: Point, next: Point): Float {
        val ax = previous.x - corner.x
        val ay = previous.y - corner.y
        val bx = next.x - corner.x
        val by = next.y - corner.y
        val dot = ax * bx + ay * by
        val magnitudes = hypot(ax, ay) * hypot(bx, by)
        if (magnitudes <= 1e-6f) return 0f
        val cosine = (dot / magnitudes).coerceIn(-1f, 1f)
        // |cos| is 0 at 90 degrees and 1 at 0 or 180; the score is its complement.
        return (1f - abs(cosine)).coerceIn(0f, 1f)
    }

    /** 1 for a comfortable page ratio, tapering to 0 at the limits. */
    private fun aspectScore(aspect: Float): Float {
        val middle = 1f / SQRT_TWO
        val upper = SQRT_TWO
        val distance = min(abs(aspect - middle), abs(aspect - upper))
        return (1f - distance / (upper - middle)).coerceIn(0f, 1f)
    }

    private fun minComponentSize(width: Int, height: Int): Int =
        // A page's border is at least most of a long edge long. A quarter of the frame's perimeter is
        // a deliberately loose floor: a page cropped by the frame still has three sides visible.
        ((width + height) / 4).coerceAtLeast(24)

    internal data class ScoredQuad(val quad: Quad, val score: Float)

    /** Diagnostic hook: the terms behind a score, so a rejection is explainable in a test. */
    internal fun probeScore(quad: Quad, gradient: GradientField, width: Int, height: Int): String {
        val coverage = gradient.supportAlong(quad, width, height)
        val area = polygonArea(quad)
        val corner = quad.corners()
            .map { (cornerPoint, previous, next) -> cornerAngleScore(cornerPoint, previous, next) }
            .average()
            .toFloat()
        return "coverage=$coverage area=$area corner=$corner" +
            " aspect=${quad.approximateAspectRatio()} score=${scoreQuad(quad, gradient, width, height)}"
    }

    private companion object {
        const val MIN_FRAME_EDGE = 48
        const val MIN_EDGE_FRACTION = 0.0008f
        const val MAX_EDGE_FRACTION = 0.22f
        const val MIN_EDGE_SUPPORT = 0.55f
        const val MIN_AREA_FRACTION = 0.10f
        const val MIN_AREA_FRACTION_MANY = 0.03f
        const val MAX_PAGES = 8
        const val OVERLAP_SHARE = 0.35f
        const val COMFORTABLE_AREA = 0.45f
        const val MIN_CORNER_SCORE = 0.62f
        const val MIN_ASPECT = 0.30f
        const val MAX_ASPECT = 3.2f
        const val EDGE_WEIGHT = 2.6f
        const val AREA_WEIGHT = 1.0f
        const val CORNER_WEIGHT = 1.2f
        const val ASPECT_WEIGHT = 0.8f
        const val SQRT_TWO = 1.41421f
    }
}

/** A quad's corners paired with their neighbours, for the angle test. */
internal fun Quad.corners(): List<Triple<Point, Point, Point>> = listOf(
    Triple(topLeft, topRight, bottomLeft),
    Triple(topRight, bottomRight, topLeft),
    Triple(bottomRight, bottomLeft, topRight),
    Triple(bottomLeft, topLeft, bottomRight),
)

/** The quad's area, in whatever units its points are in. */
internal fun polygonArea(quad: Quad): Float {
    val points = quad.points
    var sum = 0f
    for (index in points.indices) {
        val current = points[index]
        val next = points[(index + 1) % points.size]
        sum += current.x * next.y - next.x * current.y
    }
    return abs(sum) / 2f
}

/** A page's long side over its short side, from the quad's own edges. */
internal fun Quad.approximateAspectRatio(): Float {
    val topLength = hypot(topRight.x - topLeft.x, topRight.y - topLeft.y)
    val bottomLength = hypot(bottomRight.x - bottomLeft.x, bottomRight.y - bottomLeft.y)
    val leftLength = hypot(bottomLeft.x - topLeft.x, bottomLeft.y - topLeft.y)
    val rightLength = hypot(bottomRight.x - topRight.x, bottomRight.y - topRight.y)
    val width = (topLength + bottomLength) / 2f
    val height = (leftLength + rightLength) / 2f
    if (width <= 1e-6f || height <= 1e-6f) return 0f
    return max(width, height) / min(width, height)
}

/** Scales a quad from pixels into normalised coordinates, or null when it is degenerate. */
internal fun Quad.normalisedTo(width: Int, height: Int): Quad? {
    if (width <= 0 || height <= 0) return null
    val scaled = Quad(
        topLeft = Point(topLeft.x / width, topLeft.y / height),
        topRight = Point(topRight.x / width, topRight.y / height),
        bottomRight = Point(bottomRight.x / width, bottomRight.y / height),
        bottomLeft = Point(bottomLeft.x / width, bottomLeft.y / height),
    )
    // A page can be cropped by the frame, so a corner may sit slightly outside it; a corner far
    // outside means the fit is nonsense.
    if (scaled.points.any { it.x < -0.1f || it.x > 1.1f || it.y < -0.1f || it.y > 1.1f }) return null
    if (polygonArea(scaled) <= 1e-4f) return null
    return scaled
}

/** Scales a normalised quad into pixels. */
internal fun Quad.scaledTo(width: Int, height: Int): Quad = Quad(
    topLeft = Point(topLeft.x * width, topLeft.y * height),
    topRight = Point(topRight.x * width, topRight.y * height),
    bottomRight = Point(bottomRight.x * width, bottomRight.y * height),
    bottomLeft = Point(bottomLeft.x * width, bottomLeft.y * height),
)

/** A connected run of edge pixels, with the extremes a quad fit needs. */
internal class EdgeComponent(
    val size: Int,
    val minX: Int,
    val minY: Int,
    val maxX: Int,
    val maxY: Int,
    val extremes: Extrema,
)

/** The extreme points of a component along the two diagonals. */
internal class Extrema(
    val topLeft: Point,
    val topRight: Point,
    val bottomRight: Point,
    val bottomLeft: Point,
)

/** A frame's gradients: magnitude plus direction, and everything derived from them. */
internal class GradientField(
    val width: Int,
    val height: Int,
    val magnitude: FloatArray,
    val directionX: FloatArray,
    val directionY: FloatArray,
) {
    /**
     * The strongest gradient magnitude; thresholds are relative to it. Only this frame's pixels count, because the planes
     * may be larger scratch reused from a bigger frame.
     */
    val peak: Float = run {
        var best = 0f
        for (index in 0 until width * height) if (magnitude[index] > best) best = magnitude[index]
        best
    }

    /** Marks the edge pixels in [edges] and returns how many there are. */
    fun buildEdgeMap(edges: ByteArray): Int {
        val threshold = peak * GRADIENT_THRESHOLD
        var count = 0
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                val index = y * width + x
                val strength = magnitude[index]
                if (strength < threshold) continue
                // Non-maximum suppression along the gradient direction: it is what makes a soft edge
                // a one-pixel line instead of a three-pixel band.
                val gx = directionX[index]
                val gy = directionY[index]
                val norm = hypot(gx, gy)
                if (norm <= 0f) continue
                val stepX = (gx / norm).roundToInt()
                val stepY = (gy / norm).roundToInt()
                if (stepX == 0 && stepY == 0) continue
                val forward = magnitude[(y + stepY) * width + (x + stepX)]
                val backward = magnitude[(y - stepY) * width + (x - stepX)]
                if (strength < forward || strength < backward) continue
                edges[index] = 1
                count++
            }
        }
        return count
    }

    /**
     * The fraction of a quad's perimeter that lies on a real edge.
     *
     * A 3x3 neighbourhood is searched rather than the exact pixel, because a traced edge is one pixel
     * wide and a straight line drawn between two of its points rarely lands exactly on it.
     */
    fun supportAlong(quad: Quad, width: Int, height: Int): Float {
        val scaled = quad.scaledTo(width, height)
        val samples = 96
        val threshold = peak * GRADIENT_THRESHOLD
        var hits = 0
        var total = 0
        val edges = listOf(
            scaled.topLeft to scaled.topRight,
            scaled.topRight to scaled.bottomRight,
            scaled.bottomRight to scaled.bottomLeft,
            scaled.bottomLeft to scaled.topLeft,
        )
        edges.forEach { (from, to) ->
            for (step in 0 until samples) {
                val t = step.toFloat() / samples
                val x = (from.x + (to.x - from.x) * t).toInt()
                val y = (from.y + (to.y - from.y) * t).toInt()
                total++
                if (x < 1 || y < 1 || x >= width - 1 || y >= height - 1) continue
                var best = 0f
                for (offsetY in -1..1) {
                    for (offsetX in -1..1) {
                        val value = magnitude[(y + offsetY) * width + (x + offsetX)]
                        if (value > best) best = value
                    }
                }
                if (best >= threshold) hits++
            }
        }
        return if (total == 0) 0f else hits.toFloat() / total
    }

    /** Turns a component's extremes into a quad, or null when they do not form a convex shape. */
    fun fitQuadTo(component: EdgeComponent, width: Int, height: Int): Quad? {
        val extremes = component.extremes
        val quad = Quad(
            topLeft = extremes.topLeft,
            topRight = extremes.topRight,
            bottomRight = extremes.bottomRight,
            bottomLeft = extremes.bottomLeft,
        )
        if (quad.points.distinct().size < 4) return null
        if (polygonArea(quad) <= MIN_FIT_AREA * width * height) return null
        // A page is convex; if the four extremes are not, they are not its corners.
        if (!quad.isConvex()) return null
        return quad
    }

    companion object {
        /** Fraction of the peak gradient a pixel must reach to count as an edge. */
        const val GRADIENT_THRESHOLD = 0.22f

        /** The smallest quad a fit may produce, as a fraction of the frame. */
        const val MIN_FIT_AREA = 0.02f

        /**
         * The Sobel gradients of [frame], written into [magnitude], [dx] and [dy]. The planes may be reused scratch at least
         * `width * height` long, so a running viewfinder does not allocate three float planes per frame; the frame's part
         * of each is cleared first, because the border is never written.
         */
        fun of(
            frame: LumaImage,
            magnitude: FloatArray = FloatArray(frame.width * frame.height),
            dx: FloatArray = FloatArray(frame.width * frame.height),
            dy: FloatArray = FloatArray(frame.width * frame.height),
        ): GradientField {
            val w = frame.width
            val h = frame.height
            require(magnitude.size >= w * h && dx.size >= w * h && dy.size >= w * h) {
                "Gradient planes are smaller than the frame"
            }
            java.util.Arrays.fill(magnitude, 0, w * h, 0f)
            java.util.Arrays.fill(dx, 0, w * h, 0f)
            java.util.Arrays.fill(dy, 0, w * h, 0f)
            // Sobel, with the border left at zero: a page edge rarely runs exactly along the frame's
            // outermost pixel row, and clamping would invent gradients there.
            for (y in 1 until h - 1) {
                for (x in 1 until w - 1) {
                    val topLeft = frame[x - 1, y - 1]
                    val top = frame[x, y - 1]
                    val topRight = frame[x + 1, y - 1]
                    val left = frame[x - 1, y]
                    val right = frame[x + 1, y]
                    val bottomLeft = frame[x - 1, y + 1]
                    val bottom = frame[x, y + 1]
                    val bottomRight = frame[x + 1, y + 1]

                    val gx = (topRight + 2 * right + bottomRight) - (topLeft + 2 * left + bottomLeft)
                    val gy = (bottomLeft + 2 * bottom + bottomRight) - (topLeft + 2 * top + topRight)
                    val index = y * w + x
                    dx[index] = gx.toFloat()
                    dy[index] = gy.toFloat()
                    magnitude[index] = hypot(gx.toFloat(), gy.toFloat())
                }
            }
            return GradientField(w, h, magnitude, dx, dy)
        }
    }
}

/** True when a quad's four corners turn the same way all the way round. */
internal fun Quad.isConvex(): Boolean {
    val points = points
    var sign = 0
    for (index in points.indices) {
        val a = points[index]
        val b = points[(index + 1) % points.size]
        val c = points[(index + 2) % points.size]
        val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
        if (abs(cross) < 1e-3f) continue
        val current = if (cross > 0f) 1 else -1
        if (sign == 0) {
            sign = current
        } else if (sign != current) {
            return false
        }
    }
    return true
}

/**
 * Labels the edge map's 8-connected components and keeps each one's extreme points.
 *
 * A flood fill rather than a two-pass union-find: the edge map is sparse - a few percent of pixels -
 * so the fill visits each edge pixel once and computes the extremes in the same pass.
 *
 * Only the first `width * height` entries are read, because [edges] and [labels] may be larger scratch left by a bigger
 * frame. A component smaller than [minSize] is labelled (so it is not visited again) but not returned, and only returned
 * components count toward [maxComponents]: in a cluttered frame hundreds of specks come before the page in raster order.
 * [stack] must hold at least `width * height` entries.
 */
internal fun labelComponents(
    edges: ByteArray,
    labels: IntArray,
    width: Int,
    height: Int,
    maxComponents: Int = 64,
    minSize: Int = 0,
    stack: IntArray = IntArray(width * height),
): List<EdgeComponent> {
    val components = ArrayList<EdgeComponent>(8)
    var nextLabel = 0
    for (start in 0 until width * height) {
        if (edges[start].toInt() == 0 || labels[start] != 0) continue
        if (components.size >= maxComponents) break
        nextLabel++
        var top = 0
        stack[top++] = start
        labels[start] = nextLabel

        var size = 0
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var maxY = Int.MIN_VALUE
        // Indices rather than Points, so the fill allocates nothing per pixel; the Points are built once per kept component.
        var bestTopLeft = Int.MAX_VALUE
        var topLeftIndex = start
        var bestTopRight = Int.MIN_VALUE
        var topRightIndex = start
        var bestBottomRight = Int.MIN_VALUE
        var bottomRightIndex = start
        var bestBottomLeft = Int.MAX_VALUE
        var bottomLeftIndex = start

        while (top > 0) {
            val index = stack[--top]
            val x = index % width
            val y = index / width
            size++
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y

            // The two diagonals find the corners: a corner is extreme along both, an edge midpoint
            // along only one.
            val sum = x + y
            val difference = x - y
            if (sum < bestTopLeft) {
                bestTopLeft = sum
                topLeftIndex = index
            }
            if (difference > bestTopRight) {
                bestTopRight = difference
                topRightIndex = index
            }
            if (sum > bestBottomRight) {
                bestBottomRight = sum
                bottomRightIndex = index
            }
            if (difference < bestBottomLeft) {
                bestBottomLeft = difference
                bottomLeftIndex = index
            }

            for (offsetY in -1..1) {
                val nextY = y + offsetY
                if (nextY < 0 || nextY >= height) continue
                for (offsetX in -1..1) {
                    if (offsetX == 0 && offsetY == 0) continue
                    val nextX = x + offsetX
                    if (nextX < 0 || nextX >= width) continue
                    val next = nextY * width + nextX
                    if (edges[next].toInt() == 0 || labels[next] != 0) continue
                    labels[next] = nextLabel
                    stack[top++] = next
                }
            }
        }

        if (size < minSize) continue
        components += EdgeComponent(
            size = size,
            minX = minX,
            minY = minY,
            maxX = maxX,
            maxY = maxY,
            extremes = Extrema(
                topLeft = Point((topLeftIndex % width).toFloat(), (topLeftIndex / width).toFloat()),
                topRight = Point((topRightIndex % width).toFloat(), (topRightIndex / width).toFloat()),
                bottomRight = Point((bottomRightIndex % width).toFloat(), (bottomRightIndex / width).toFloat()),
                bottomLeft = Point((bottomLeftIndex % width).toFloat(), (bottomLeftIndex / width).toFloat()),
            ),
        )
    }
    return components
}

/** Downscales a frame to at most [maxEdge] on its long side, by repeated 2x box averaging. */
internal fun LumaImage.downscaledTo(maxEdge: Int): LumaImage {
    var current = this
    // Halving repeatedly rather than sampling once: a single nearest-neighbour pass would alias a
    // page's edge into a dotted line and the edge map would lose it.
    while (max(current.width, current.height) / 2 >= maxEdge) {
        current = current.halved()
    }
    return current
}

/** Averages 2x2 blocks. */
internal fun LumaImage.halved(): LumaImage {
    val newWidth = max(1, width / 2)
    val newHeight = max(1, height / 2)
    val output = ByteArray(newWidth * newHeight)
    for (y in 0 until newHeight) {
        for (x in 0 until newWidth) {
            val sourceX = x * 2
            val sourceY = y * 2
            val sum = get(sourceX, sourceY) +
                get(min(sourceX + 1, width - 1), sourceY) +
                get(sourceX, min(sourceY + 1, height - 1)) +
                get(min(sourceX + 1, width - 1), min(sourceY + 1, height - 1))
            output[y * newWidth + x] = (sum / 4).toByte()
        }
    }
    return LumaImage(newWidth, newHeight, output)
}

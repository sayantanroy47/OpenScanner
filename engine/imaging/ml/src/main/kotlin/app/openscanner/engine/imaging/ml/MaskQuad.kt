// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.ml

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * The page's outline read off a page mask, and how well an outline covers the mask (S4), step for step as
 * `tools/train/page_mask/maskquad.py`, the reference it was measured with.
 *
 * A mask says, for every cell of an [n] x [n] grid laid over the picture (squashed square, like the model's input), whether that
 * cell is page. Four corners regressed straight from a picture can fly off one at a time; a page region cannot, because every
 * cell of it votes. [quad] reads the outline off the region:
 * 1. the page is the biggest 4-connected piece of cells whose logit is above 0;
 * 2. its edge points sit where the logit crosses 0 between a page cell and a neighbour that is not (a page cell on the grid's
 *    border gives a point on the border);
 * 3. their convex hull, in pixels of the picture;
 * 4. the hull is cut to four sides by dropping, again and again, the side whose two neighbours, extended to meet, add the least
 *    area: a corner the mask rounds off, or that a finger hides, comes back where the sides meet;
 * 5. each side is fitted again to the edge points near it, away from its ends, and neighbouring sides are intersected.
 *
 * [cover] scores any outline against the mask (soft Dice), which is how [MlStillJudge] picks between outlines.
 */
object MaskQuad {
    /** The page must cover at least this share of the grid. */
    const val MIN_SHARE = 0.02f

    /** Edge points within this many grid cells of a side belong to it. */
    private const val NEAR = 1.5
    private const val SPAN_FIRST = 0.1
    private const val SPAN_LAST = 0.9
    private const val MIN_POINTS = 6
    private const val MIN_EDGE_POINTS = 8

    /** A refitted corner may move this many grid cells from the hull's corner; further, the hull's corner is kept. */
    private const val MAX_MOVE = 3.0

    /** The softness of an outline's edge when it is drawn on the grid for [cover], in cells. */
    private const val TAU = 0.5

    /** Beyond this many softness widths the edge's sigmoid is taken as exactly 0 or 1. */
    private const val SIGMOID_SATURATES = 30.0

    /**
     * The outline in [logits] (row-major, [n] x [n], > 0 is page) as fractions of a [width] x [height] picture, TL, TR, BR, BL
     * clockwise from the corner nearest the top left; null when no piece of page is big enough or no outline fits it.
     */
    fun quad(logits: FloatArray, n: Int, width: Int, height: Int): Quad? {
        require(logits.size >= n * n) { "A $n x $n mask needs ${n * n} values, got ${logits.size}" }
        val page = biggestPiece(logits, n) ?: return null
        val sx = width.toDouble() / n
        val sy = height.toDouble() / n
        val points = edgePoints(logits, page, n, sx, sy)
        if (points.size / 2 < MIN_EDGE_POINTS) return null
        val hull = hull(points)
        if (hull.size < 4) return null
        val four = toFour(hull) ?: return null
        val refitted = refit(order(four), points, max(sx, sy))
        return Quad(
            Point((refitted[0][0] / width).toFloat(), (refitted[0][1] / height).toFloat()),
            Point((refitted[1][0] / width).toFloat(), (refitted[1][1] / height).toFloat()),
            Point((refitted[2][0] / width).toFloat(), (refitted[2][1] / height).toFloat()),
            Point((refitted[3][0] / width).toFloat(), (refitted[3][1] / height).toFloat()),
        )
    }

    /** The page probability of every cell: the logistic of [logits]. */
    fun probabilities(logits: FloatArray, n: Int): DoubleArray = DoubleArray(n * n) { 1.0 / (1.0 + exp(-logits[it].toDouble())) }

    /**
     * How well [quad] (fractions of the picture) covers the page whose cell probabilities are [p] ([probabilities]): the soft Dice
     * of [p] with the quad drawn on the grid with edges [TAU] cells soft. 1 is a perfect cover.
     */
    fun cover(p: DoubleArray, n: Int, quad: Quad): Double {
        val q = DoubleArray(8)
        quad.points.forEachIndexed { i, pt ->
            q[i * 2] = pt.x.toDouble() * n
            q[i * 2 + 1] = pt.y.toDouble() * n
        }
        var area2 = 0.0
        for (i in 0 until 4) {
            val j = (i + 1) % 4
            area2 += q[i * 2] * q[j * 2 + 1] - q[i * 2 + 1] * q[j * 2]
        }
        val sign = if (area2 >= 0) 1.0 else -1.0
        val ax = DoubleArray(4) { q[it * 2] }
        val ay = DoubleArray(4) { q[it * 2 + 1] }
        val nx = DoubleArray(4)
        val ny = DoubleArray(4)
        for (i in 0 until 4) {
            val j = (i + 1) % 4
            val dx = q[j * 2] - q[i * 2]
            val dy = q[j * 2 + 1] - q[i * 2 + 1]
            val len = hypot(dx, dy) + 1e-9
            // The signed distance to side i, positive inside, over the softness: sign * (dx * (y - ay) - dy * (x - ax)) / len / TAU.
            nx[i] = -sign * dy / len / TAU
            ny[i] = sign * dx / len / TAU
        }
        var both = 0.0
        var drawn = 0.0
        var page = 0.0
        for (y in 0 until n) {
            val cy = y + 0.5
            for (x in 0 until n) {
                val cx = x + 0.5
                var v = 1.0
                for (i in 0 until 4) {
                    val s = nx[i] * (cx - ax[i]) + ny[i] * (cy - ay[i])
                    v *= when {
                        s > SIGMOID_SATURATES -> 1.0
                        s < -SIGMOID_SATURATES -> 0.0
                        else -> 1.0 / (1.0 + exp(-s))
                    }
                    if (v == 0.0) break
                }
                val pc = p[y * n + x]
                both += pc * v
                drawn += v
                page += pc
            }
        }
        return 2 * both / (page + drawn + 1e-9)
    }

    /** The cells of the biggest 4-connected piece of page (the first found, in row order, on a tie), or null when too small. */
    internal fun biggestPiece(logits: FloatArray, n: Int): BooleanArray? {
        val seen = BooleanArray(n * n)
        val label = IntArray(n * n)
        val stack = IntArray(n * n)
        var bestLabel = 0
        var bestSize = 0
        var next = 0
        for (start in 0 until n * n) {
            if (logits[start] <= 0f || seen[start]) continue
            next++
            var top = 0
            stack[top++] = start
            seen[start] = true
            var size = 0
            while (top > 0) {
                val i = stack[--top]
                label[i] = next
                size++
                val x = i % n
                val y = i / n
                if (y > 0) top = push(logits, seen, stack, top, i - n)
                if (y < n - 1) top = push(logits, seen, stack, top, i + n)
                if (x > 0) top = push(logits, seen, stack, top, i - 1)
                if (x < n - 1) top = push(logits, seen, stack, top, i + 1)
            }
            if (size > bestSize) {
                bestSize = size
                bestLabel = next
            }
        }
        if (bestSize < MIN_SHARE * n * n) return null
        return BooleanArray(n * n) { label[it] == bestLabel }
    }

    private fun push(logits: FloatArray, seen: BooleanArray, stack: IntArray, top: Int, i: Int): Int {
        if (logits[i] <= 0f || seen[i]) return top
        seen[i] = true
        stack[top] = i
        return top + 1
    }

    /** x, y pairs, in pixels of the picture, of the page's edge: zero crossings of the logit, linear between cell centres. */
    internal fun edgePoints(logits: FloatArray, page: BooleanArray, n: Int, sx: Double, sy: Double): DoubleArray {
        val out = ArrayList<Double>()
        for (y in 0 until n) {
            for (x in 0 until n) {
                val i = y * n + x
                if (!page[i]) continue
                val a = logits[i].toDouble()
                for (d in 0 until 4) {
                    val dx = DX[d]
                    val dy = DY[d]
                    val nx = x + dx
                    val ny = y + dy
                    val t = if (nx in 0 until n && ny in 0 until n) {
                        if (page[ny * n + nx]) continue
                        val b = logits[ny * n + nx].toDouble()
                        (if (a - b > 1e-6) a / (a - b) else 0.5).coerceIn(0.0, 1.0)
                    } else {
                        0.5
                    }
                    out += (x + 0.5 + dx * t) * sx
                    out += (y + 0.5 + dy * t) * sy
                }
            }
        }
        return out.toDoubleArray()
    }

    /** Andrew's monotone chain over x, y pairs, duplicates dropped; the hull's corners in order round it. */
    internal fun hull(points: DoubleArray): List<DoubleArray> {
        val sorted = (0 until points.size / 2).map { doubleArrayOf(points[it * 2], points[it * 2 + 1]) }
            .sortedWith(compareBy<DoubleArray>({ it[0] }, { it[1] }))
        val unique = ArrayList<DoubleArray>(sorted.size)
        for (p in sorted) if (unique.isEmpty() || unique.last()[0] != p[0] || unique.last()[1] != p[1]) unique += p
        if (unique.size < 3) return unique
        fun cross(o: DoubleArray, a: DoubleArray, b: DoubleArray) = (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
        val lower = ArrayList<DoubleArray>()
        for (p in unique) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), p) <= 0) lower.removeAt(lower.size - 1)
            lower += p
        }
        val upper = ArrayList<DoubleArray>()
        for (p in unique.asReversed()) {
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), p) <= 0) upper.removeAt(upper.size - 1)
            upper += p
        }
        return lower.subList(0, lower.size - 1) + upper.subList(0, upper.size - 1)
    }

    /** [polygon] (convex, corners in order) cut to four sides, each time removing the side that adds the least area; or null. */
    internal fun toFour(polygon: List<DoubleArray>): List<DoubleArray>? {
        val v = polygon.map { it.copyOf() }.toMutableList()
        while (v.size > 4) {
            val n = v.size
            var best = -1
            var bestCost = Double.MAX_VALUE
            var bestPoint: DoubleArray? = null
            for (i in 0 until n) {
                val a = v[(i - 1 + n) % n]
                val b = v[i]
                val c = v[(i + 1) % n]
                val d = v[(i + 2) % n]
                val p = meet(a, b, c, d) ?: continue
                // The new corner must lie beyond the removed side, ahead of both sides it extends.
                if ((p[0] - b[0]) * (b[0] - a[0]) + (p[1] - b[1]) * (b[1] - a[1]) <= 0) continue
                if ((p[0] - c[0]) * (c[0] - d[0]) + (p[1] - c[1]) * (c[1] - d[1]) <= 0) continue
                val cost = abs((p[0] - b[0]) * (c[1] - b[1]) - (p[1] - b[1]) * (c[0] - b[0])) / 2
                if (cost < bestCost) {
                    best = i
                    bestCost = cost
                    bestPoint = p
                }
            }
            if (best < 0 || bestPoint == null) return null
            v[best] = bestPoint
            v.removeAt((best + 1) % n)
        }
        return v
    }

    /** The four corners clockwise on screen, from the one with the smallest x + y. */
    internal fun order(q: List<DoubleArray>): List<DoubleArray> {
        val cx = q.sumOf { it[0] } / q.size
        val cy = q.sumOf { it[1] } / q.size
        val byAngle = q.sortedBy { atan2(it[1] - cy, it[0] - cx) }
        val start = byAngle.indices.minBy { byAngle[it][0] + byAngle[it][1] }
        return List(4) { byAngle[(start + it) % 4] }
    }

    /** Each side fitted (total least squares) to the edge points near it, neighbours intersected; a corner that moves too far is kept. */
    private fun refit(q: List<DoubleArray>, points: DoubleArray, cell: Double): List<DoubleArray> {
        val near = NEAR * cell
        val lines = List(4) { i ->
            val a = q[i]
            val b = q[(i + 1) % 4]
            val len = hypot(b[0] - a[0], b[1] - a[1])
            val ux = (b[0] - a[0]) / len
            val uy = (b[1] - a[1]) / len
            var mx = 0.0
            var my = 0.0
            val chosen = ArrayList<Int>()
            for (k in 0 until points.size / 2) {
                val px = points[k * 2] - a[0]
                val py = points[k * 2 + 1] - a[1]
                val t = (px * ux + py * uy) / len
                val dist = abs(-px * uy + py * ux)
                if (dist <= near && t >= SPAN_FIRST && t <= SPAN_LAST) {
                    chosen += k
                    mx += points[k * 2]
                    my += points[k * 2 + 1]
                }
            }
            if (chosen.size < MIN_POINTS) return@List doubleArrayOf(a[0], a[1], b[0], b[1])
            mx /= chosen.size
            my /= chosen.size
            var sxx = 0.0
            var sxy = 0.0
            var syy = 0.0
            for (k in chosen) {
                val dx = points[k * 2] - mx
                val dy = points[k * 2 + 1] - my
                sxx += dx * dx
                sxy += dx * dy
                syy += dy * dy
            }
            // The principal axis of the scatter: the eigenvector of the larger eigenvalue.
            val half = (sxx - syy) / 2
            val lambda = (sxx + syy) / 2 + sqrt(half * half + sxy * sxy)
            var dx = sxy
            var dy = lambda - sxx
            if (abs(dx) + abs(dy) < 1e-12) {
                dx = if (sxx >= syy) 1.0 else 0.0
                dy = if (sxx >= syy) 0.0 else 1.0
            }
            doubleArrayOf(mx, my, mx + dx, my + dy)
        }
        return List(4) { i ->
            val before = lines[(i + 3) % 4]
            val after = lines[i]
            val p = meet(
                doubleArrayOf(before[0], before[1]),
                doubleArrayOf(before[2], before[3]),
                doubleArrayOf(after[0], after[1]),
                doubleArrayOf(after[2], after[3]),
            )
            if (p != null && hypot(p[0] - q[i][0], p[1] - q[i][1]) <= MAX_MOVE * cell) p else q[i]
        }
    }

    /** Where line p0p1 meets line q0q1, or null when they are (nearly) parallel. */
    private fun meet(p0: DoubleArray, p1: DoubleArray, q0: DoubleArray, q1: DoubleArray): DoubleArray? {
        val d1x = p1[0] - p0[0]
        val d1y = p1[1] - p0[1]
        val d2x = q1[0] - q0[0]
        val d2y = q1[1] - q0[1]
        val den = d1x * d2y - d1y * d2x
        if (abs(den) < 1e-12) return null
        val t = ((q0[0] - p0[0]) * d2y - (q0[1] - p0[1]) * d2x) / den
        return doubleArrayOf(p0[0] + t * d1x, p0[1] + t * d1y)
    }

    private val DX = intArrayOf(1, -1, 0, 0)
    private val DY = intArrayOf(0, 0, 1, -1)
}

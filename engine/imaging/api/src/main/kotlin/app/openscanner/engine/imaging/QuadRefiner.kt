// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.tan

/**
 * Puts a detected outline on the page's real edges, in the full-size still (FR-CAP-002).
 *
 * The page detector looks at a 192-pixel picture, so its corners are only roughly where the page is: a corner 2 % of the
 * picture off is its usual answer, and on a page that fills half the frame that tilts the straightened page by a degree or
 * more, which is the skew people see. The still has the detail the detector threw away. Each side of the outline is looked
 * for again there, as a straight edge near where the detector put it:
 *
 * - along the side, at [STATIONS] places, the picture is read across a band of [BAND] of the picture's diagonal, and the
 *   strongest steps in brightness are kept, all of one polarity: paper lighter than the table, or darker, whichever the
 *   band's inner half is on average. Voting by the strongest steps instead let the dark lines printed on a page outvote
 *   its own edge, and the side then snapped onto a line of text;
 * - a line is fitted through them with RANSAC, so a pen, a finger or a printed box crossing the band is outvoted, and the
 *   line nearest the detector's side wins a near tie, so an inner frame printed on the page is not taken for its edge;
 * - a side with too little support keeps the detector's line, and the corners are where the four lines meet.
 *
 * The answer is the detector's own outline whenever the lines do not make a sensible page: a corner that moved further than
 * twice the band, or an outline that is no longer convex. Measured on the Mendeley corner set (1,063 photos, labels on the
 * paper's edge), straightened pages tilted by more than 2 degrees went from 54 % to 37 %, and by more than 4 degrees from
 * 34 % to 21 %.
 */
object QuadRefiner {
    /** How many places along a side the edge is looked for. */
    const val STATIONS = 48

    /** The half-width of the band searched either side of the detector's line, as a share of the picture's diagonal. */
    const val BAND = 0.06f

    /**
     * The band once the corner model ([DocumentDetector.refineCorners]) has put the corners right (S1): they are then within
     * a pixel or two, and the full band let a text block or a printed frame parallel to the
     * edge win the side, cutting into the page (SmartDoc corner error 0.7 % of the page with this band, 2.0 % with [BAND]).
     */
    const val NARROW_BAND = 0.03f

    /**
     * The narrow band's limit as a share of the outline's own diagonal (S3). A page that fills a third of the picture sits inside
     * a band tied to the picture's size: the fit could reach the printed text block and took a side off the page. Tied to the
     * outline as well, SmartDoc's outlines more than 8 % of the page off went from 4.6 % to 1.4 % (paired CI -6.0...-0.9 points, no
     * page worse), corner error p90 from 7.4 % to 2.9 %; Mendeley, whose pages fill the picture, is unchanged. 0.02 tightens tilt
     * on SmartDoc further but costs Mendeley 2 points over 2 degrees; 0.08 keeps most of the old fault.
     *
     * 0.035 since S8 (round 4), measured through the app's own chain on S1's held-out photographs, end to end: at 0.05 the fit still
     * left the corner model's line for print near the edge of small, light pages (SmartDoc outlines more than 2 % off went from 7 %
     * after the corner model to 18 % after the fit). At 0.035 SmartDoc's wrong outlines go 18.5 % -> 14.4 % (9 pages better, none
     * worse), Mendeley's 48.2 % -> 46.6 % (9 better, 4 worse; over 2 degrees of tilt 4 better, 7 worse). 0.025 gives SmartDoc 13.0 %
     * but costs Mendeley 2.3 points over 2 degrees.
     */
    const val OUTLINE_BAND = 0.035f

    /** The share of [STATIONS] that must lie on the fitted line for a side to be moved. */
    private const val MIN_SUPPORT = 0.5f

    /** The most a fitted side may turn from the detector's side, in degrees. */
    private const val MAX_TURN_DEGREES = 15.0

    /** How far, in pixels, a found step may be from the line and still count for it. */
    private const val INLIER_PX = 1.5f

    /** How much a candidate line loses for being away from the detector's side, at the edge of the band. */
    private const val DISTANCE_PENALTY = 0.5f
    private const val BLUR_SIGMA = 1.2
    private const val RANSAC_TRIES = 150
    private const val CANDIDATES_PER_STATION = 5
    private const val MIN_STEP = 4f
    private const val MIN_SIDE_PX = 20f
    private const val FIRST_STATION = 0.08f
    private const val LAST_STATION = 0.92f
    private const val MAX_CORNER_MOVE = 2f
    private const val NEAR_MIN_PX = 3f
    private const val NEAR_SHARE = 3f

    /** The band for fitting [quad], whose corners the corner model has placed, in a picture [width] x [height]. */
    fun narrowBandFor(quad: Quad, width: Int, height: Int): Float {
        val p = quad.points
        val first = hypot((p[2].x - p[0].x) * width, (p[2].y - p[0].y) * height)
        val second = hypot((p[3].x - p[1].x) * width, (p[3].y - p[1].y) * height)
        val outline = (first + second) / 2f
        return minOf(NARROW_BAND, OUTLINE_BAND * outline / hypot(width.toFloat(), height.toFloat()))
    }

    /**
     * The outline [quad] (fractions of [image]) moved onto the page's edges in [image], or [quad] itself when the edges cannot
     * be found with confidence. [image] should be the still at around 1,000 to 1,600 pixels on its long side: the band and the
     * tolerances are in that picture's pixels. [band] is the search half-width as a share of the picture's diagonal.
     */
    fun refine(image: LumaImage, quad: Quad, band: Float = BAND, nearPolarity: Boolean = false): Quad {
        val w = image.width
        val h = image.height
        if (w < MIN_SIDE_PX || h < MIN_SIDE_PX) return quad
        val blurred = blurredOnce(image, BLUR_SIGMA)
        val px = FloatArray(8)
        quad.points.forEachIndexed { i, p ->
            px[i * 2] = p.x * w
            px[i * 2 + 1] = p.y * h
        }
        val cx = (px[0] + px[2] + px[4] + px[6]) / 4f
        val cy = (px[1] + px[3] + px[5] + px[7]) / 4f
        val bandPx = band * hypot(w.toFloat(), h.toFloat())
        val random = java.util.Random(1)
        // Each side as a point and a direction: the fitted line, or the detector's when nothing better was found.
        val lines = Array(4) { side ->
            val a = side * 2
            val b = ((side + 1) % 4) * 2
            fitSide(blurred, w, h, px[a], px[a + 1], px[b], px[b + 1], cx, cy, bandPx, random, nearPolarity)
                ?: floatArrayOf(px[a], px[a + 1], px[b], px[b + 1])
        }
        val out = FloatArray(8)
        for (corner in 0 until 4) {
            val before = lines[(corner + 3) % 4]
            val after = lines[corner]
            val meet = intersect(before, after) ?: return quad
            if (hypot(meet[0] - px[corner * 2], meet[1] - px[corner * 2 + 1]) > MAX_CORNER_MOVE * bandPx) return quad
            out[corner * 2] = meet[0].coerceIn(0f, w.toFloat())
            out[corner * 2 + 1] = meet[1].coerceIn(0f, h.toFloat())
        }
        val refined = Quad(
            Point(out[0] / w, out[1] / h),
            Point(out[2] / w, out[3] / h),
            Point(out[4] / w, out[5] / h),
            Point(out[6] / w, out[7] / h),
        )
        return if (isConvex(refined)) refined else quad
    }

    /**
     * The side from (ax, ay) to (bx, by) found again in the picture, as two points on it (x0, y0, x1, y1), or null when the
     * picture does not show a straight edge there with enough support.
     */
    @Suppress("LongParameterList", "CyclomaticComplexMethod", "LongMethod")
    private fun fitSide(
        img: FloatArray,
        w: Int,
        h: Int,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        cx: Float,
        cy: Float,
        band: Float,
        random: java.util.Random,
        nearPolarity: Boolean,
    ): FloatArray? {
        val dx = bx - ax
        val dy = by - ay
        val length = hypot(dx, dy)
        if (length < MIN_SIDE_PX) return null
        val ux = dx / length
        val uy = dy / length
        // The normal points into the page, so a positive step is paper lighter than what is outside it.
        var nx = -uy
        var ny = ux
        if ((cx - (ax + bx) / 2f) * nx + (cy - (ay + by) / 2f) * ny < 0f) {
            nx = -nx
            ny = -ny
        }
        val half = maxOf(4f, band)
        val steps = floor(2 * half + 0.5f).toInt() + 1
        // The step across the band at each station: the brightness read on three parallel lines, then a central difference.
        val step = Array(STATIONS) { FloatArray(steps) }
        val hasInside = BooleanArray(STATIONS)
        val profile = FloatArray(steps)
        val inside = BooleanArray(steps)
        // The band's two halves, beyond the side and within it, for which way the side steps.
        var innerSum = 0.0
        var innerCount = 0
        var outerSum = 0.0
        var outerCount = 0
        // The few pixels either side of the line itself, for [nearPolarity].
        val near = maxOf(NEAR_MIN_PX, half / NEAR_SHARE)
        var nearIn = 0.0
        var nearInCount = 0
        var nearOut = 0.0
        var nearOutCount = 0
        for (station in 0 until STATIONS) {
            val t = FIRST_STATION + (LAST_STATION - FIRST_STATION) * station / (STATIONS - 1)
            val baseX = ax + t * dx
            val baseY = ay + t * dy
            for (k in 0 until steps) {
                val s = -half + k
                val x = baseX + s * nx
                val y = baseY + s * ny
                inside[k] = x >= 1f && x < w - 2f && y >= 1f && y < h - 2f
                if (inside[k]) hasInside[station] = true
                profile[k] = (
                    sample(img, w, h, x - ux, y - uy) + sample(img, w, h, x, y) + sample(img, w, h, x + ux, y + uy)
                ) / 3f
            }
            val row = step[station]
            for (k in 1 until steps - 1) row[k] = if (inside[k]) (profile[k + 1] - profile[k - 1]) / 2f else 0f
            for (k in 0 until steps) {
                if (!inside[k]) continue
                val s = -half + k
                if (s >= 1f && s <= near) {
                    nearIn += profile[k]
                    nearInCount++
                } else if (s <= -1f && s >= -near) {
                    nearOut += profile[k]
                    nearOutCount++
                }
                if (k >= steps / 2) {
                    innerSum += profile[k]
                    innerCount++
                } else {
                    outerSum += profile[k]
                    outerCount++
                }
            }
        }
        // Which way the side steps: towards the page, lighter when the page is lighter than what lies beyond it on average.
        if (innerCount == 0 || outerCount == 0) return null
        val nearStep = if (nearInCount > 0 && nearOutCount > 0) nearIn / nearInCount - nearOut / nearOutCount else 0.0
        val sign = if (nearPolarity && nearStep != 0.0) {
            if (nearStep > 0) 1f else -1f
        } else if (innerSum / innerCount >= outerSum / outerCount) {
            1f
        } else {
            -1f
        }
        val positives = ArrayList<Float>()
        for (row in step) {
            for (k in row.indices) {
                row[k] = maxOf(0f, row[k] * sign)
                if (row[k] > 0f) positives += row[k]
            }
        }
        val floorStep = maxOf(MIN_STEP, median(positives))

        // The candidates: up to [CANDIDATES_PER_STATION] strongest local peaks a station, each placed to a fraction of a pixel.
        val candStation = ArrayList<Int>()
        val candT = ArrayList<Float>()
        val candS = ArrayList<Float>()
        val candW = ArrayList<Float>()
        for (station in 0 until STATIONS) {
            if (!hasInside[station]) continue
            val r = step[station]
            val peaks = (1 until steps - 1).filter { k -> r[k] >= r[k - 1] && r[k] >= r[k + 1] && r[k] > floorStep }
                .sortedByDescending { r[it] }
                .take(CANDIDATES_PER_STATION)
            val t = FIRST_STATION + (LAST_STATION - FIRST_STATION) * station / (STATIONS - 1)
            for (k in peaks) {
                val denominator = r[k - 1] - 2 * r[k] + r[k + 1]
                val offset = if (abs(denominator) > 1e-6f) 0.5f * (r[k - 1] - r[k + 1]) / denominator else 0f
                candStation += station
                candT += t * length
                candS += -half + k + offset.coerceIn(-0.5f, 0.5f)
                candW += r[k]
            }
        }
        val count = candS.size
        val needed = STATIONS * MIN_SUPPORT
        if (count < needed) return null
        val totalWeight = candW.sum()
        val maxBeta = tan(Math.toRadians(MAX_TURN_DEGREES)).toFloat()
        var bestScore = Double.NEGATIVE_INFINITY
        var bestAlpha = 0f
        var bestBeta = 0f
        val seen = BooleanArray(STATIONS)
        repeat(RANSAC_TRIES) {
            val i = random.nextInt(count)
            var j = random.nextInt(count - 1)
            if (j >= i) j++
            if (candStation[i] == candStation[j]) return@repeat
            val beta = (candS[j] - candS[i]) / (candT[j] - candT[i])
            if (abs(beta) > maxBeta) return@repeat
            val alpha = candS[i] - beta * candT[i]
            seen.fill(false)
            var stations = 0
            var weight = 0f
            for (c in 0 until count) {
                if (abs(candS[c] - (alpha + beta * candT[c])) < INLIER_PX) {
                    weight += candW[c]
                    if (!seen[candStation[c]]) {
                        seen[candStation[c]] = true
                        stations++
                    }
                }
            }
            val middle = alpha + beta * length / 2f
            val score = stations * (1.0 - DISTANCE_PENALTY * abs(middle) / half) + 1e-3 * weight / (totalWeight + 1e-6)
            if (score > bestScore) {
                bestScore = score
                bestAlpha = alpha
                bestBeta = beta
            }
        }
        if (bestScore == Double.NEGATIVE_INFINITY) return null
        if (supportOf(candStation, candT, candS, bestAlpha, bestBeta, count, seen) < needed) return null
        // Two rounds of weighted least squares on the inliers settle the line to a fraction of a pixel.
        repeat(2) {
            var sw = 0.0
            var st = 0.0
            var ss = 0.0
            var stt = 0.0
            var sts = 0.0
            for (c in 0 until count) {
                if (abs(candS[c] - (bestAlpha + bestBeta * candT[c])) >= INLIER_PX) continue
                val wt = candW[c].toDouble()
                sw += wt
                st += wt * candT[c]
                ss += wt * candS[c]
                stt += wt * candT[c] * candT[c]
                sts += wt * candT[c] * candS[c]
            }
            val det = sw * stt - st * st
            if (sw <= 0.0 || abs(det) < 1e-9) return@repeat
            bestBeta = ((sw * sts - st * ss) / det).toFloat()
            bestAlpha = ((ss - bestBeta * st) / sw).toFloat()
        }
        return floatArrayOf(
            ax + nx * bestAlpha,
            ay + ny * bestAlpha,
            bx + nx * (bestAlpha + bestBeta * length),
            by + ny * (bestAlpha + bestBeta * length),
        )
    }

    /** How many stations have a candidate on the line s = alpha + beta * t. */
    @Suppress("LongParameterList")
    private fun supportOf(
        station: List<Int>,
        t: List<Float>,
        s: List<Float>,
        alpha: Float,
        beta: Float,
        count: Int,
        seen: BooleanArray,
    ): Int {
        seen.fill(false)
        var stations = 0
        for (c in 0 until count) {
            if (abs(s[c] - (alpha + beta * t[c])) < INLIER_PX && !seen[station[c]]) {
                seen[station[c]] = true
                stations++
            }
        }
        return stations
    }

    private fun median(values: MutableList<Float>): Float {
        if (values.isEmpty()) return 0f
        values.sort()
        val mid = values.size / 2
        return if (values.size % 2 == 1) values[mid] else (values[mid - 1] + values[mid]) / 2f
    }

    /** Where the lines through (x0, y0)-(x1, y1) of [a] and [b] cross, or null when they are parallel. */
    private fun intersect(a: FloatArray, b: FloatArray): FloatArray? {
        val d1x = a[2] - a[0]
        val d1y = a[3] - a[1]
        val d2x = b[2] - b[0]
        val d2y = b[3] - b[1]
        val den = d1x * d2y - d1y * d2x
        if (abs(den) < 1e-9f) return null
        val t = ((b[0] - a[0]) * d2y - (b[1] - a[1]) * d2x) / den
        return floatArrayOf(a[0] + t * d1x, a[1] + t * d1y)
    }

    /** Bilinear brightness at (x, y), reading the nearest edge pixel beyond the picture. */
    internal fun sample(img: FloatArray, w: Int, h: Int, x: Float, y: Float): Float {
        val cx = x.coerceIn(0f, w - 1f)
        val cy = y.coerceIn(0f, h - 1f)
        val x0 = cx.toInt().coerceAtMost(w - 2)
        val y0 = cy.toInt().coerceAtMost(h - 2)
        val fx = cx - x0
        val fy = cy - y0
        val i = y0 * w + x0
        val top = img[i] + (img[i + 1] - img[i]) * fx
        val bottom = img[i + w] + (img[i + w + 1] - img[i + w]) * fx
        return top + (bottom - top) * fy
    }

    /**
     * The last still blurred, and its blur. One still is blurred by the fit, the outline check and every rescue offer's fit in
     * turn, the same 1,280-pixel picture with the same sigma: about 20 million multiply-adds each time on the capture path. The
     * entry is weak on the picture, so a still that is gone takes its blur with it, and only one is ever kept.
     */
    private val blurs = java.util.WeakHashMap<LumaImage, Pair<Double, FloatArray>>()

    /**
     * [gaussianBlur] of [image], from the cache when [image] (the same object) was blurred with [sigma] last. The array is shared:
     * callers only read it.
     */
    internal fun blurredOnce(image: LumaImage, sigma: Double): FloatArray {
        synchronized(blurs) {
            blurs[image]?.let { (s, data) -> if (s == sigma) return data }
        }
        val data = gaussianBlur(image, sigma)
        synchronized(blurs) {
            blurs.clear()
            blurs[image] = sigma to data
        }
        return data
    }

    /** The picture blurred by a Gaussian of [sigma] pixels, separably, as floats. */
    internal fun gaussianBlur(image: LumaImage, sigma: Double): FloatArray {
        val w = image.width
        val h = image.height
        val radius = kotlin.math.ceil(3 * sigma).toInt()
        val kernel = FloatArray(2 * radius + 1) { i -> exp(-((i - radius) * (i - radius)) / (2 * sigma * sigma)).toFloat() }
        val total = kernel.sum()
        for (i in kernel.indices) kernel[i] /= total
        val across = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var sum = 0f
                for (k in -radius..radius) {
                    val sx = (x + k).coerceIn(0, w - 1)
                    sum += kernel[k + radius] * (image.luminance[row + sx].toInt() and 0xFF)
                }
                across[row + x] = sum
            }
        }
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0f
                for (k in -radius..radius) {
                    val sy = (y + k).coerceIn(0, h - 1)
                    sum += kernel[k + radius] * across[sy * w + x]
                }
                out[y * w + x] = sum
            }
        }
        return out
    }

    private fun isConvex(q: Quad): Boolean {
        val p = q.points
        var sign = 0
        for (i in 0 until 4) {
            val a = p[i]
            val b = p[(i + 1) % 4]
            val c = p[(i + 2) % 4]
            val cross = (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
            if (abs(cross) < 1e-9f) return false
            val s = if (cross > 0) 1 else -1
            if (sign == 0)
                sign = s
            else if (s != sign)
                return false
        }
        return true
    }
}

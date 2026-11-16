// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.tan

/**
 * The last look at an outline's sides, in the page's own straightened frame (audit3 S7): no strip of table, wall or rug is left
 * along an edge of the saved page.
 *
 * [QuadRefiner] fits each side to the strongest step of one polarity in the still. Where the table beyond the page has edges of
 * its own (a poster's border, a folded cloth, the edge of a sheet below), a side could settle on one of those, a few pixels off
 * the paper, and that few pixels is the dark wedge or the coloured strip the person sees along the saved page. Here each side is
 * read again across a band in the frame the page will be straightened into, where every side runs along an axis:
 * - at [STATIONS] places along the side, the band's outer and inner thirds give a local "not paper" and "paper" level, and the
 *   paper's edge is where the reading crosses from one to the other with [RUN] pixels of each on either side. A step inside the
 *   table (both sides "not paper") or a printed line (too thin for a run) is not a crossing;
 * - a line through the crossings is chosen by trying pairs of stations a half, a third and a quarter of the side apart, kept when
 *   it holds [MIN_SUPPORT] of the stations within [INLIER_PX], and settled by least squares;
 * - the line is then moved inward to the inner envelope of the crossings: until [ENVELOPE_QUANTILE] of them lie on it or beyond,
 *   by at most [ENVELOPE_MAX] of the page across. A sheet that curls or bends at one end leaves no wedge: a hair of paper is cut
 *   instead, which on a printed page is margin;
 * - a side that would then reach further into the paper anywhere along it than that envelope allows keeps its line: a sheet bent
 *   in the middle has no straight side that is both clean and whole, and cutting through what is printed is worse than a strip.
 * A side without that evidence keeps its line. The corners are where the four lines meet; the outline is kept as it was when a
 * corner would move more than [MAX_CORNER_MOVE] bands or the outline would no longer be convex.
 *
 * Measured on S1's held-out photographs through the app's own still chain, decoded as the app decodes them (`audit3/S7.md`):
 * straightened pages with a strip of background wider than 1 % of a side went from 56.6 % to 45.3 % on Mendeley and from 18.1 % to
 * 10.6 % on SmartDoc; pages tilted over 2 or 4 degrees and outlines on the wrong object did not change beyond the confidence
 * interval. Erring inside the paper costs corner error against labels drawn on the paper's edge: SmartDoc's 90th percentile went
 * from 2.84 % to 3.18 % of the page. It costs under a millisecond a still on a desktop JVM (90th percentile 1.4 ms).
 */
object EdgeSnap {
    /** The band's half-width as a share of the outline's shorter measured side, held within [MIN_BAND_PX]..[MAX_BAND_PX]. */
    const val BAND = 0.06f
    const val MIN_BAND_PX = 6
    const val MAX_BAND_PX = 48

    /** How many places along a side the edge is read. */
    const val STATIONS = 64

    /** The share of [STATIONS] that must agree on a line for a side to move. */
    const val MIN_SUPPORT = 0.3f

    /** How many pixels of "not paper" and of "paper" must lie either side of a crossing. */
    const val RUN = 3

    /** The share of a side's crossings that must lie on or beyond it once it is moved to their inner envelope. */
    const val ENVELOPE_QUANTILE = 0.95

    /** The most a side moves inward to that envelope, as a share of the page across. */
    const val ENVELOPE_MAX = 0.015f

    /** The most a corner may move, in bands. */
    const val MAX_CORNER_MOVE = 1.6f

    private const val FIRST_STATION = 0.06
    private const val LAST_STATION = 0.94
    private const val MIN_CONTRAST = 12f
    private const val INLIER_PX = 1.5
    private const val MAX_TURN_DEGREES = 5.0
    private const val ENVELOPE_REACH = 0.03
    private const val MIN_SIDE_PX = 40.0
    private const val CENTRE_PENALTY = 0.5
    private const val BLUR_SIGMA = 1.2

    /** How much further than [ENVELOPE_MAX] a side may reach into the paper, in pixels, for the edge's own blur. */
    private const val CUT_SLACK_PX = 2.0

    /** The strips either side of the line read for [snap]'s nearPolarity: a third of the band, at least 3 pixels. */
    private const val NEAR_SHARE = 3
    private const val NEAR_MIN_PX = 3

    /**
     * [quad] (fractions of [still], the still at about 1,280 pixels) with each side put on the paper's edge as read in the page's
     * straightened frame, or [quad] itself when no side moves or the result would not be a page.
     */
    fun snap(still: LumaImage, quad: Quad, nearPolarity: Boolean = false): Quad {
        val w = still.width
        val h = still.height
        val q = DoubleArray(8)
        quad.points.forEachIndexed { i, p ->
            q[i * 2] = p.x.toDouble() * w
            q[i * 2 + 1] = p.y.toDouble() * h
        }
        val width = (dist(q, 0, 1) + dist(q, 3, 2)) / 2
        val height = (dist(q, 0, 3) + dist(q, 1, 2)) / 2
        if (width < MIN_SIDE_PX || height < MIN_SIDE_PX) return quad
        val map = Frame.of(q, width, height) ?: return quad
        val img = QuadRefiner.blurredOnce(still, BLUR_SIGMA)
        val band = floor(BAND * minOf(width, height) + 0.5).toInt().coerceIn(MIN_BAND_PX, MAX_BAND_PX)
        val reads = Array(4) { side -> readSide(img, w, h, map, side, width, height, band) }
        // Which way the paper steps, lighter than what lies beyond it or darker, is the page's, not each side's (S8): a picture or a
        // dark block printed along one side made that side's inner band darker than the table, its "paper" was the print, and the
        // side was put on the picture's edge, cutting it and the margin off (SmartDoc's magazine pages, held out: 9 of 216 fixed).
        // The sides vote, so one side with a large dark picture cannot outweigh three plain ones; a tie goes to the summed contrast.
        // With [nearPolarity] (a small page, its line already on the paper's edge) the step is read from the few pixels either side of
        // the line itself: on a page with a narrow margin the band's inner third is print, darker than a light table, and the vote then
        // put the sides on the print block's edge, inside the paper (S9: SmartDoc's magazine page, held out).
        val contrasts = reads.mapNotNull { it?.let { r -> if (nearPolarity) r.nearStep else r.innerSum - r.outerSum } }
        val votes = contrasts.count { it > 0 } - contrasts.count { it < 0 }
        val sign = if (votes > 0 || (votes == 0 && contrasts.sum() >= 0)) 1.0 else -1.0
        // Each side as two points in the straightened frame: the line read again, or the outline's own side.
        val lines = Array(4) { side ->
            reads[side]?.let { fitSide(it, sign, side, width, height, band) } ?: frameSide(side, width, height)
        }
        val out = DoubleArray(8)
        for (corner in 0 until 4) {
            val meet = intersect(lines[(corner + 3) % 4], lines[corner]) ?: return quad
            val (x, y) = map.toStill(meet[0], meet[1]) ?: return quad
            if (hypot(x - q[corner * 2], y - q[corner * 2 + 1]) > MAX_CORNER_MOVE * band) return quad
            out[corner * 2] = x
            out[corner * 2 + 1] = y
        }
        if (!isConvex(out)) return quad
        for (i in 0 until 4) {
            out[i * 2] = out[i * 2].coerceIn(0.0, w.toDouble())
            out[i * 2 + 1] = out[i * 2 + 1].coerceIn(0.0, h.toDouble())
        }
        return Quad(
            Point((out[0] / w).toFloat(), (out[1] / h).toFloat()),
            Point((out[2] / w).toFloat(), (out[3] / h).toFloat()),
            Point((out[4] / w).toFloat(), (out[5] / h).toFloat()),
            Point((out[6] / w).toFloat(), (out[7] / h).toFloat()),
        )
    }

    /** One side's readings across its band ([readSide]): what [fitSide] fits a line to. */
    private class SideRead(
        val profiles: Array<FloatArray>,
        val valid: Array<BooleanArray>,
        val along: DoubleArray,
        val inner: DoubleArray,
        val outer: DoubleArray,
        val read: BooleanArray,
        val innerSum: Double,
        val outerSum: Double,
        /** The mean reading just inside the line less the mean just outside it, over [NEAR_SHARE] of the band. */
        val nearStep: Double,
    )

    /**
     * The side [side] (0 top, 1 right, 2 bottom, 3 left) read across its band at [STATIONS] places, in the straightened frame, with
     * each place's "not paper" (outer third) and "paper" (inner third) level; null when no place could be read.
     */
    @Suppress("LongParameterList")
    private fun readSide(
        img: FloatArray,
        w: Int,
        h: Int,
        map: Frame,
        side: Int,
        width: Double,
        height: Double,
        band: Int,
    ): SideRead? {
        val length = if (side % 2 == 0) width else height
        val span = 2 * band + 1
        val profiles = Array(STATIONS) { FloatArray(span) }
        val valid = Array(STATIONS) { BooleanArray(span) }
        val along = DoubleArray(STATIONS) { (FIRST_STATION + (LAST_STATION - FIRST_STATION) * it / (STATIONS - 1)) * length }
        val point = DoubleArray(2)
        for (k in 0 until STATIONS) {
            for (j in 0 until span) {
                frameAt(side, width, height, along[k], (j - band).toDouble(), point)
                val at = map.toStill(point[0], point[1])
                if (at == null || at.first < 0 || at.first > w - 1 || at.second < 0 || at.second > h - 1) continue
                valid[k][j] = true
                profiles[k][j] = QuadRefiner.sample(img, w, h, at.first.toFloat(), at.second.toFloat())
            }
        }
        val outerEnd = -band / 3.0
        val innerStart = band / 3.0
        val inner = DoubleArray(STATIONS)
        val outer = DoubleArray(STATIONS)
        val read = BooleanArray(STATIONS)
        var innerSum = 0.0
        var outerSum = 0.0
        var readCount = 0
        val near = maxOf(NEAR_MIN_PX, band / NEAR_SHARE)
        var nearIn = 0.0
        var nearInCount = 0
        var nearOut = 0.0
        var nearOutCount = 0
        for (k in 0 until STATIONS) {
            for (j in 0 until span) {
                if (!valid[k][j]) continue
                val s = j - band
                if (s in 1..near) {
                    nearIn += profiles[k][j]
                    nearInCount++
                } else if (s in -near..-1) {
                    nearOut += profiles[k][j]
                    nearOutCount++
                }
            }
        }
        val nearStep = if (nearInCount > 0 && nearOutCount > 0) nearIn / nearInCount - nearOut / nearOutCount else 0.0
        val scratch = ArrayList<Float>(span)
        for (k in 0 until STATIONS) {
            val o = medianWhere(profiles[k], valid[k], scratch) { j -> j - band <= outerEnd }
            val i = medianWhere(profiles[k], valid[k], scratch) { j -> j - band >= innerStart }
            if (o == null || i == null) continue
            read[k] = true
            inner[k] = i
            outer[k] = o
            innerSum += i
            outerSum += o
            readCount++
        }
        if (readCount == 0) return null
        return SideRead(profiles, valid, along, inner, outer, read, innerSum, outerSum, nearStep)
    }

    /**
     * The side [side] fitted again from its readings [sr], with the paper stepping lighter ([sign] 1) or darker (-1) than what lies
     * beyond it, as two points of the straightened frame; null when the picture does not show its edge with enough agreement.
     */
    @Suppress("LongParameterList", "CyclomaticComplexMethod", "LongMethod", "NestedBlockDepth")
    private fun fitSide(
        sr: SideRead,
        sign: Double,
        side: Int,
        width: Double,
        height: Double,
        band: Int,
    ): DoubleArray? {
        val length = if (side % 2 == 0) width else height
        val across = if (side % 2 == 0) height else width
        val span = 2 * band + 1
        val profiles = sr.profiles
        val valid = sr.valid
        val along = sr.along
        val inner = sr.inner
        val outer = sr.outer
        val read = sr.read
        val candStation = ArrayList<Int>()
        val candS = ArrayList<Double>()
        val thresholds = ArrayList<Double>()
        val level = DoubleArray(span)
        for (k in 0 until STATIONS) {
            if (!read[k] || (inner[k] - outer[k]) * sign < MIN_CONTRAST) continue
            val threshold = (inner[k] + outer[k]) / 2
            thresholds += threshold
            for (j in 0 until span) level[j] = if (valid[k][j]) (profiles[k][j] - threshold) * sign else NOT_READ
            for (j in RUN until span - RUN) {
                if (!(level[j - 1] <= 0 && level[j] > 0)) continue
                var clean = true
                for (r in 1..RUN) if (level[j - r] > 0) clean = false
                for (r in 0 until RUN) if (level[j + r] <= 0) clean = false
                if (!clean) continue
                val f = level[j - 1] / (level[j - 1] - level[j])
                candStation += k
                candS += (j - 1 - band) + f
            }
        }
        val count = candS.size
        val needed = MIN_SUPPORT * STATIONS
        if (count < needed) return null
        val byStation = Array(STATIONS) { ArrayList<Int>() }
        for (c in 0 until count) byStation[candStation[c]] += c
        val maxBeta = tan(Math.toRadians(MAX_TURN_DEGREES))
        val seen = BooleanArray(STATIONS)
        var bestScore = Double.NEGATIVE_INFINITY
        var bestAlpha = 0.0
        var bestBeta = 0.0
        var bestSupport = 0
        for (gap in intArrayOf(STATIONS / 2, STATIONS / 3, STATIONS / 4)) {
            for (k in 0 until STATIONS - gap) {
                for (a in byStation[k]) {
                    for (b in byStation[k + gap]) {
                        val beta = (candS[b] - candS[a]) / (along[candStation[b]] - along[candStation[a]])
                        if (abs(beta) > maxBeta) continue
                        val alpha = candS[a] - beta * along[candStation[a]]
                        val support = supportOf(candStation, candS, along, alpha, beta, seen)
                        val score = support - CENTRE_PENALTY * abs(alpha + beta * length / 2) / band
                        if (score > bestScore) {
                            bestScore = score
                            bestAlpha = alpha
                            bestBeta = beta
                            bestSupport = support
                        }
                    }
                }
            }
        }
        if (bestScore == Double.NEGATIVE_INFINITY || bestSupport < needed) return null
        // Two rounds of least squares on the crossings within [INLIER_PX] of the line settle it.
        repeat(2) {
            var n = 0.0
            var st = 0.0
            var ss = 0.0
            var stt = 0.0
            var sts = 0.0
            for (c in 0 until count) {
                val t = along[candStation[c]]
                if (abs(candS[c] - (bestAlpha + bestBeta * t)) >= INLIER_PX) continue
                n += 1.0
                st += t
                ss += candS[c]
                stt += t * t
                sts += t * candS[c]
            }
            val det = n * stt - st * st
            if (n < 2 || abs(det) < 1e-9) return@repeat
            bestBeta = (n * sts - st * ss) / det
            bestAlpha = (ss - bestBeta * st) / n
        }
        bestAlpha += envelopeShift(candStation, candS, along, bestAlpha, bestBeta, across)
        // A bent sheet has no straight side that is both clean and whole: a side read off its bent stretch would cut through
        // what is printed near the edge elsewhere. Such a side keeps its line.
        thresholds.sort()
        val paperLevel = if (thresholds.size % 2 == 1) {
            thresholds[thresholds.size / 2]
        } else {
            (thresholds[thresholds.size / 2 - 1] + thresholds[thresholds.size / 2]) / 2
        }
        val cut = deepestCut(profiles, valid, along, bestAlpha, bestBeta, band, paperLevel, sign)
        if (cut > ENVELOPE_MAX * across + CUT_SLACK_PX) return null
        val a = DoubleArray(2)
        val b = DoubleArray(2)
        frameAt(side, width, height, 0.0, bestAlpha, a)
        frameAt(side, width, height, length, bestAlpha + bestBeta * length, b)
        return doubleArrayOf(a[0], a[1], b[0], b[1])
    }

    /**
     * How far inward the line s = alpha + beta * t moves to the inner envelope of the crossings: per station the crossing nearest
     * the line (within [ENVELOPE_REACH] of the page across), and [ENVELOPE_QUANTILE] of those lying on or beyond the moved line.
     */
    private fun envelopeShift(
        station: List<Int>,
        s: List<Double>,
        along: DoubleArray,
        alpha: Double,
        beta: Double,
        across: Double,
    ): Double {
        val reach = ENVELOPE_REACH * across
        val nearest = DoubleArray(STATIONS)
        val has = BooleanArray(STATIONS)
        for (c in s.indices) {
            val k = station[c]
            val d = s[c] - (alpha + beta * along[k])
            if (abs(d) > reach) continue
            if (!has[k] || abs(d) < abs(nearest[k])) {
                nearest[k] = d
                has[k] = true
            }
        }
        val deviations = (0 until STATIONS).filter { has[it] }.map { nearest[it] }.sorted()
        if (deviations.isEmpty()) return 0.0
        // The quantile with linear interpolation between the two nearest ranks.
        val position = (deviations.size - 1) * ENVELOPE_QUANTILE
        val low = floor(position).toInt()
        val high = minOf(low + 1, deviations.size - 1)
        val quantile = deviations[low] + (deviations[high] - deviations[low]) * (position - low)
        return quantile.coerceIn(0.0, ENVELOPE_MAX * across)
    }

    /**
     * The furthest the line s = alpha + beta * t reaches into the paper at any station: past the first run of [RUN] paper-level
     * readings ([paperLevel], on the paper's side by [sign]) inward of where the side was.
     */
    @Suppress("LongParameterList")
    private fun deepestCut(
        profiles: Array<FloatArray>,
        valid: Array<BooleanArray>,
        along: DoubleArray,
        alpha: Double,
        beta: Double,
        band: Int,
        paperLevel: Double,
        sign: Double,
    ): Double {
        var deepest = 0.0
        for (k in 0 until STATIONS) {
            val reach = alpha + beta * along[k]
            if (reach <= 0) continue
            val profile = profiles[k]
            val ok = valid[k]
            for (j in 0 until profile.size - RUN) {
                if (j - band <= 0) continue
                var paper = true
                for (r in 0 until RUN) if (!ok[j + r] || (profile[j + r] - paperLevel) * sign <= 0) paper = false
                if (paper) {
                    deepest = maxOf(deepest, reach - (j - band))
                    break
                }
            }
        }
        return deepest
    }

    /** How many stations have a crossing within [INLIER_PX] of the line s = alpha + beta * t. */
    private fun supportOf(
        station: List<Int>,
        s: List<Double>,
        along: DoubleArray,
        alpha: Double,
        beta: Double,
        seen: BooleanArray,
    ): Int {
        seen.fill(false)
        var stations = 0
        for (c in s.indices) {
            val k = station[c]
            if (!seen[k] && abs(s[c] - (alpha + beta * along[k])) < INLIER_PX) {
                seen[k] = true
                stations++
            }
        }
        return stations
    }

    /** The median of [values] where [valid] and [where] hold for the index, or null when there is none. */
    private inline fun medianWhere(
        values: FloatArray,
        valid: BooleanArray,
        scratch: ArrayList<Float>,
        where: (Int) -> Boolean,
    ): Double? {
        scratch.clear()
        for (j in values.indices) if (valid[j] && where(j)) scratch += values[j]
        if (scratch.isEmpty()) return null
        scratch.sort()
        val mid = scratch.size / 2
        return if (scratch.size % 2 == 1) scratch[mid].toDouble() else (scratch[mid - 1].toDouble() + scratch[mid]) / 2.0
    }

    /**
     * The straightened frame's point for [side] at [t] along it and [s] across it (positive into the page), into [out]. The top
     * runs left to right, the right side top to bottom, the bottom right to left and the left side bottom to top.
     */
    private fun frameAt(side: Int, width: Double, height: Double, t: Double, s: Double, out: DoubleArray) {
        when (side) {
            0 -> {
                out[0] = t
                out[1] = s
            }

            1 -> {
                out[0] = width - s
                out[1] = t
            }

            2 -> {
                out[0] = width - t
                out[1] = height - s
            }

            else -> {
                out[0] = s
                out[1] = height - t
            }
        }
    }

    /** The outline's own side [side] in the straightened frame, as two points. */
    private fun frameSide(side: Int, width: Double, height: Double): DoubleArray {
        val a = DoubleArray(2)
        val b = DoubleArray(2)
        frameAt(side, width, height, 0.0, 0.0, a)
        frameAt(side, width, height, if (side % 2 == 0) width else height, 0.0, b)
        return doubleArrayOf(a[0], a[1], b[0], b[1])
    }

    private fun dist(q: DoubleArray, i: Int, j: Int): Double = hypot(q[i * 2] - q[j * 2], q[i * 2 + 1] - q[j * 2 + 1])

    /** Where the lines through (x0, y0)-(x1, y1) of [a] and [b] cross, or null when they are parallel. */
    private fun intersect(a: DoubleArray, b: DoubleArray): DoubleArray? {
        val d1x = a[2] - a[0]
        val d1y = a[3] - a[1]
        val d2x = b[2] - b[0]
        val d2y = b[3] - b[1]
        val den = d1x * d2y - d1y * d2x
        if (abs(den) < 1e-9) return null
        val t = ((b[0] - a[0]) * d2y - (b[1] - a[1]) * d2x) / den
        return doubleArrayOf(a[0] + t * d1x, a[1] + t * d1y)
    }

    private fun isConvex(q: DoubleArray): Boolean {
        var sign = 0
        for (i in 0 until 4) {
            val ax = q[i * 2]
            val ay = q[i * 2 + 1]
            val bx = q[((i + 1) % 4) * 2]
            val by = q[((i + 1) % 4) * 2 + 1]
            val cx = q[((i + 2) % 4) * 2]
            val cy = q[((i + 2) % 4) * 2 + 1]
            val cross = (bx - ax) * (cy - by) - (by - ay) * (cx - bx)
            if (abs(cross) < 1e-9) return false
            val s = if (cross > 0) 1 else -1
            if (sign == 0)
                sign = s
            else if (s != sign)
                return false
        }
        return true
    }

    private const val NOT_READ = -1e9

    /** The projective map from the straightened frame (width x height) onto the outline in the still (Heckbert's square to quad). */
    private class Frame(private val m: DoubleArray, private val width: Double, private val height: Double) {
        /** The still's point for the frame's ([x], [y]), or null at the line at infinity. */
        fun toStill(x: Double, y: Double): Pair<Double, Double>? {
            val u = x / width
            val v = y / height
            val z = m[6] * u + m[7] * v + 1.0
            if (abs(z) < 1e-12) return null
            return (m[0] * u + m[1] * v + m[2]) / z to (m[3] * u + m[4] * v + m[5]) / z
        }

        companion object {
            fun of(q: DoubleArray, width: Double, height: Double): Frame? {
                val dx1 = q[2] - q[4]
                val dx2 = q[6] - q[4]
                val dy1 = q[3] - q[5]
                val dy2 = q[7] - q[5]
                val sx = q[0] - q[2] + q[4] - q[6]
                val sy = q[1] - q[3] + q[5] - q[7]
                val den = dx1 * dy2 - dx2 * dy1
                if (abs(den) < 1e-12) return null
                val g = (sx * dy2 - dx2 * sy) / den
                val hh = (dx1 * sy - sx * dy1) / den
                val m = doubleArrayOf(
                    q[2] - q[0] + g * q[2], q[6] - q[0] + hh * q[6], q[0],
                    q[3] - q[1] + g * q[3], q[7] - q[1] + hh * q[7], q[1],
                    g, hh,
                )
                return Frame(m, width, height)
            }
        }
    }
}

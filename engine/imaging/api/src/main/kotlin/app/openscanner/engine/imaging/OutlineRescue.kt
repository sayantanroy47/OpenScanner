// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The still in colour at about 640 pixels on its long side, for judging outlines (S3). Packed ARGB, as a bitmap's pixels are.
 * Only an outline with a side that shows no edge ever reads it, so nothing is converted for most stills.
 */
class StillColour(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(argb.size >= width * height) { "A ${width}x$height picture needs ${width * height} pixels, got ${argb.size}" }
    }

    companion object {
        /** The long side kept: the size the evidence was measured at. */
        const val EDGE = 640

        /** [pixels] shrunk by a box filter so the long side is at most [EDGE]; what the pipeline hands a still's colour on as. */
        fun of(pixels: IntArray, width: Int, height: Int): StillColour {
            val longer = max(width, height)
            if (longer <= EDGE) return StillColour(width, height, pixels)
            val outW = max(1, width * EDGE / longer)
            val outH = max(1, height * EDGE / longer)
            val out = IntArray(outW * outH)
            for (oy in 0 until outH) {
                val y0 = oy * height / outH
                val y1 = max(y0 + 1, (oy + 1) * height / outH)
                for (ox in 0 until outW) {
                    val x0 = ox * width / outW
                    val x1 = max(x0 + 1, (ox + 1) * width / outW)
                    var r = 0
                    var g = 0
                    var b = 0
                    for (y in y0 until y1) {
                        val row = y * width
                        for (x in x0 until x1) {
                            val c = pixels[row + x]
                            r += c shr RED and BYTE
                            g += c shr GREEN and BYTE
                            b += c and BYTE
                        }
                    }
                    val n = (y1 - y0) * (x1 - x0)
                    out[oy * outW + ox] = (BYTE shl ALPHA) or ((r / n) shl RED) or ((g / n) shl GREEN) or (b / n)
                }
            }
            return StillColour(outW, outH, out)
        }

        internal const val RED = 16
        internal const val GREEN = 8
        internal const val ALPHA = 24
        internal const val BYTE = 0xFF
    }
}

/**
 * Another look at an outline a side of which shows no page edge (S3).
 *
 * The misses on photographs are mostly not a wrong object. Of the 61 held-out Mendeley outlines more than 8 % of the page off
 * (`audit/S3.md`), read by eye: 41 are the right page with a corner or two flown off, so two or three sides are right and the rest
 * are not; 12 are another object or a second sheet; 8 are errors in the labels. So:
 *
 * 1. an outline with a side that shows an edge at fewer than [WEAK_SIDE] of its places is doubted, and only that one (a quarter of
 *    stills): an outline that shows all four sides is never touched, so a page the chain has right cannot be spoilt;
 * 2. the sides that do show an edge are kept, and from their free ends rays are swept ([FAN_TURN] degrees each way): a ray scores by
 *    how far from the corner the picture keeps stepping one way, which a page's edge does and a pattern does not. Where the two best
 *    rays cross is the lost corner ([offers]). This is the Hough-and-rank idea of Tropin et al. (Computer Optics 2021) cut down
 *    to the case at hand, so it costs tens of thousands of reads and not an accumulator;
 * 3. the caller adds the detector's own answers on five crops of the still, which do not depend on its one answer on the whole;
 * 4. the best [OFFERS_KEPT] by side support go through the corner model and the narrow fit, and one replaces the outline only when
 *    the picture's evidence for it beats the outline's by more than [SWITCH_MARGIN] ([Evidence]): the colour step along its sides,
 *    how much of what lies inside it runs along its axes once it is rectified, whether its corners imply a phone's focal length, its
 *    share of the picture, and whether it leans on the picture's border.
 *
 * Fitted on the training photographs only (5 folds for the margin: fixed 13 outlines and broke 1), read on S1's held-out photographs
 * (`tools/train/corner_refiner/s3chain.py`, the reference this file was written from).
 * With page_corners_v3, which trained on those photographs:
 * Mendeley outlines more than 8 % off 21.7 % -> 18.8 % (CI -4.9...-1.3 points, 9 fixed, none broken), tilted over 4 degrees 22.7 % ->
 * 19.4 %; SmartDoc no page worse. With the fair baseline model, which did not: 28.8 % -> 25.6 % and 31.1 % -> 26.9 %. Luma alone instead
 * of colour fixes less and turned one SmartDoc page wrong, so without [StillColour] there is no rescue. Most of Mendeley's misses
 * stay: for those nothing offered is near the page, or the evidence does not clear the margin. The leaflet on patterned cloth and
 * the stacked sheets are among them.
 */
object OutlineRescue {
    /** A side is doubted when fewer than this share of its places show a step: wrong outlines 0.28 at the median, right ones 1.0. */
    const val WEAK_SIDE = 0.6f

    /** How many offers go through the corner model and the fit. */
    const val OFFERS_KEPT = 3

    /** How far an offer's evidence must beat the outline's: set by 5 folds on the training photographs. */
    const val SWITCH_MARGIN = 3f

    /** An offer closer than this to the outline (share of the picture, any corner) is the same outline. */
    const val SAME_OUTLINE = 0.015f

    /** The most a swept ray turns from where the outline's own side went, in degrees. */
    private const val FAN_TURN = 40f
    private const val FAN_STEP = 0.75f

    /** The same, when the corner is not lost but has slid along a side that is right. */
    private const val SLIDE_TURN = 4f
    private const val SPACING = 4f
    private const val STEP_GREY = 8f
    private const val READ_OFF = 3f
    private const val MIN_HITS = 6
    private const val RAYS_KEPT = 3
    private const val PEAKS = 8
    private const val RAY_APART = 2f
    private const val REACH = 1.3f
    private const val STATIONS = 32
    private const val MIN_OFFER_SIDE = 0.5f
    private const val MIN_MOVE = 0.015f
    private const val OFFERS_APART = 0.02f
    private const val OFFERS_MADE = 4
    private const val BLUR_SIGMA = 1.2
    private const val MARGIN = 2f

    /** The still's brightness at about 640 pixels, blurred the way every read below expects. */
    class Look(still: LumaImage) {
        val width = still.width
        val height = still.height
        internal val grey: FloatArray = QuadRefiner.gaussianBlur(still, BLUR_SIGMA)
    }

    /**
     * For each side of [quad] (x, y pairs in pixels of [look]; side i runs from corner i to corner i + 1), the share of its
     * [STATIONS] places where the brightness 3 pixels inside and 3 outside differ by [STEP_GREY], one way round: the larger of the
     * two ways, within two pixels of the line. A side needs no exact position to be recognised, and a texture steps both ways.
     */
    fun sideSupport(look: Look, quad: FloatArray): FloatArray {
        val cx = (quad[0] + quad[2] + quad[4] + quad[6]) / 4f
        val cy = (quad[1] + quad[3] + quad[5] + quad[7]) / 4f
        return FloatArray(4) { side ->
            val ax = quad[side * 2]
            val ay = quad[side * 2 + 1]
            val dx = quad[(side + 1) % 4 * 2] - ax
            val dy = quad[(side + 1) % 4 * 2 + 1] - ay
            val length = hypot(dx, dy)
            if (length < MIN_SIDE) return@FloatArray 0f
            var nx = -dy / length
            var ny = dx / length
            if ((cx - (ax + dx / 2)) * nx + (cy - (ay + dy / 2)) * ny < 0f) {
                nx = -nx
                ny = -ny
            }
            var up = 0
            var down = 0
            for (k in 0 until STATIONS) {
                val t = SIDE_FIRST + SIDE_SPAN * (k + 0.5f) / STATIONS
                val bx = ax + t * dx
                val by = ay + t * dy
                if (!(bx > 2f && bx < look.width - 3f && by > 2f && by < look.height - 3f)) continue
                var best = 0f
                var s = -2f
                while (s <= 2f) {
                    val step = read(look, bx + (s + READ_OFF) * nx, by + (s + READ_OFF) * ny) -
                        read(look, bx + (s - READ_OFF) * nx, by + (s - READ_OFF) * ny)
                    if (abs(step) > abs(best)) best = step
                    s += 2f
                }
                if (best >= STEP_GREY) up++
                if (best <= -STEP_GREY) down++
            }
            max(up, down).toFloat() / STATIONS
        }
    }

    /** True when a side of [quad] shows no edge: the only outlines looked at again. */
    fun isDoubted(look: Look, quad: FloatArray): Boolean = sideSupport(look, quad).any { it < WEAK_SIDE }

    /** [quad] in the pixels of a picture [width] x [height], corner after corner. */
    fun pixels(quad: Quad, width: Int, height: Int): FloatArray = FloatArray(8).also { out ->
        quad.points.forEachIndexed { i, p ->
            out[i * 2] = p.x * width
            out[i * 2 + 1] = p.y * height
        }
    }

    /** [pixels] back to fractions of the picture, kept inside it. */
    fun quad(pixels: FloatArray, width: Int, height: Int): Quad {
        fun point(i: Int) = Point(
            (pixels[i * 2] / width).coerceIn(0f, 1f),
            (pixels[i * 2 + 1] / height).coerceIn(0f, 1f),
        )
        return Quad(point(0), point(1), point(2), point(3))
    }

    /** One swept ray that shows an edge: where it heads, how many pixels of edge it runs, and where the edge stops. */
    private class Ray(val score: Float, val degrees: Float, val runs: Float)

    /**
     * Outlines that keep the sides of [quad] the picture shows and look again for the rest, in pixels of [look], at most
     * [OFFERS_MADE], those with the best support first. Which sides are kept decides what is searched: two sides that meet keep
     * their corner, and the opposite one is where two rays cross; one side kept leaves two corners, each where its ray's edge stops;
     * two facing sides, or three, leave corners that only slid along them.
     */
    fun offers(look: Look, quad: FloatArray): List<FloatArray> {
        val width = look.width
        val height = look.height
        val strong = sideSupport(look, quad).map { it >= WEAK_SIDE }
        val kept = strong.count { it }
        if (kept == 0 || kept == 4) return emptyList()
        val reach = max(width, height) * REACH
        val made = ArrayList<FloatArray>()
        when (kept) {
            1 -> {
                val i = strong.indexOf(true)
                made += stops(look, quad, (i + 1) % 4, (i + 2) % 4, i, (i + 3) % 4, FAN_TURN, reach)
            }

            2 -> {
                if (strong[0] == strong[2]) {
                    val first = strong.indexOf(false)
                    for (side in listOf(first, (first + 2) % 4)) {
                        made += stops(look, quad, (side + 3) % 4, side, (side + 2) % 4, (side + 1) % 4, SLIDE_TURN, reach)
                    }
                } else {
                    for (i in 0 until 4) {
                        if (!strong[i] || !strong[(i + 1) % 4]) continue
                        val b = (i + 2) % 4
                        val lost = (i + 3) % 4
                        val fromB = fan(look, at(quad, b), heading(quad, b, lost), reach, FAN_TURN)
                        val fromD = fan(look, at(quad, i), heading(quad, i, lost), reach, FAN_TURN)
                        for (rb in fromB) {
                            for (rd in fromD) {
                                val meet = cross(at(quad, b), rb.degrees, at(quad, i), rd.degrees) ?: continue
                                made += quad.copyOf().also {
                                    it[lost * 2] = meet[0]
                                    it[lost * 2 + 1] = meet[1]
                                }
                            }
                        }
                    }
                }
            }

            else -> {
                val side = strong.indexOf(false)
                made += stops(look, quad, (side + 3) % 4, side, (side + 2) % 4, (side + 1) % 4, SLIDE_TURN, reach)
            }
        }
        val scored = made.filter { isPlausible(it, width, height) && moved(it, quad) >= MIN_MOVE * max(width, height) }
            .mapNotNull { offer ->
                val support = sideSupport(look, offer)
                val least = support.min()
                if (least >= MIN_OFFER_SIDE) offer to support.sum() + least else null
            }
            .sortedByDescending { it.second }
        val picked = ArrayList<FloatArray>()
        for ((offer, _) in scored) {
            if (picked.all { moved(it, offer) > OFFERS_APART * max(width, height) }) picked += offer
            if (picked.size == OFFERS_MADE) break
        }
        return picked
    }

    /** [outlines] (pixels of [look]) best first by the support of their sides, cut to [OFFERS_KEPT]. */
    fun bestOffers(look: Look, outlines: List<FloatArray>): List<FloatArray> =
        outlines.sortedByDescending { offer ->
            val support = sideSupport(look, offer)
            support.sum() + support.min()
        }.take(OFFERS_KEPT)

    /** Rays from corners [a] and [b] toward [c] and [d]: each pair of rays gives corners where their edges stop. */
    @Suppress("LongParameterList")
    private fun stops(
        look: Look,
        quad: FloatArray,
        a: Int,
        c: Int,
        b: Int,
        d: Int,
        turn: Float,
        reach: Float,
    ): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        val fromA = fan(look, at(quad, a), heading(quad, a, c), reach, turn)
        val fromB = fan(look, at(quad, b), heading(quad, b, d), reach, turn)
        for (ra in fromA) {
            for (rb in fromB) {
                val offer = quad.copyOf()
                offer[c * 2] = quad[a * 2] + ra.runs * cosd(ra.degrees)
                offer[c * 2 + 1] = quad[a * 2 + 1] + ra.runs * sind(ra.degrees)
                offer[d * 2] = quad[b * 2] + rb.runs * cosd(rb.degrees)
                offer[d * 2 + 1] = quad[b * 2 + 1] + rb.runs * sind(rb.degrees)
                out += offer
            }
        }
        return out
    }

    /**
     * Rays from (origin) within [turn] degrees of [degrees]. A ray scores +1 for each place that steps and -1 for each that does
     * not, one polarity at a time; its best running total is how far the edge goes from the corner. The best of them, apart by
     * [RAY_APART] degrees.
     */
    private fun fan(look: Look, origin: FloatArray, degrees: Float, reach: Float, turn: Float): List<Ray> {
        val width = look.width
        val height = look.height
        val rays = (2 * turn / FAN_STEP).toInt() + 1
        val places = ((reach - SPACING) / SPACING).toInt()
        if (places < MIN_PLACES) return emptyList()
        val found = ArrayList<Ray>()
        for (polarity in 0 until 2) {
            val sign = if (polarity == 0) 1f else -1f
            val top = IntArray(rays)
            val end = IntArray(rays)
            for (r in 0 until rays) {
                val a = degrees - turn + r * FAN_STEP
                val ux = cosd(a)
                val uy = sind(a)
                var walk = 0
                var best = Int.MIN_VALUE
                for (p in 0 until places) {
                    val d = SPACING * (p + 1)
                    val bx = origin[0] + ux * d
                    val by = origin[1] + uy * d
                    val inside = bx > 2f && bx < width - 3f && by > 2f && by < height - 3f
                    val step = read(look, bx - uy * READ_OFF, by + ux * READ_OFF) - read(look, bx + uy * READ_OFF, by - ux * READ_OFF)
                    walk += if (inside && step * sign >= STEP_GREY) 1 else -1
                    if (walk > best) {
                        best = walk
                        end[r] = p
                    }
                }
                top[r] = best
            }
            (0 until rays).sortedByDescending { top[it] }.take(PEAKS).forEach { r ->
                if (top[r] >= MIN_HITS) {
                    found += Ray(top[r] * SPACING, degrees - turn + r * FAN_STEP, SPACING * (end[r] + 1))
                }
            }
        }
        val kept = ArrayList<Ray>()
        for (ray in found.sortedByDescending { it.score }) {
            if (kept.all { abs(it.degrees - ray.degrees) > RAY_APART }) kept += ray
            if (kept.size == RAYS_KEPT) break
        }
        return kept
    }

    private fun at(quad: FloatArray, corner: Int) = floatArrayOf(quad[corner * 2], quad[corner * 2 + 1])

    private fun heading(quad: FloatArray, from: Int, to: Int): Float =
        Math.toDegrees(
            atan2((quad[to * 2 + 1] - quad[from * 2 + 1]).toDouble(), (quad[to * 2] - quad[from * 2]).toDouble()),
        ).toFloat()

    private fun cosd(degrees: Float) = cos(degrees * PI.toFloat() / HALF_TURN)

    private fun sind(degrees: Float) = sin(degrees * PI.toFloat() / HALF_TURN)

    /** Where the line through [a] at [aDegrees] meets the one through [b] at [bDegrees]; null when they do not. */
    private fun cross(a: FloatArray, aDegrees: Float, b: FloatArray, bDegrees: Float): FloatArray? {
        val n1x = -sind(aDegrees)
        val n1y = cosd(aDegrees)
        val n2x = -sind(bDegrees)
        val n2y = cosd(bDegrees)
        val c1 = n1x * a[0] + n1y * a[1]
        val c2 = n2x * b[0] + n2y * b[1]
        val den = n1x * n2y - n1y * n2x
        if (abs(den) < 1e-6f) return null
        return floatArrayOf((c1 * n2y - n1y * c2) / den, (n1x * c2 - c1 * n2x) / den)
    }

    private fun moved(a: FloatArray, b: FloatArray): Float =
        (0 until 4).maxOf { hypot(a[it * 2] - b[it * 2], a[it * 2 + 1] - b[it * 2 + 1]) }

    private fun read(look: Look, x: Float, y: Float) = QuadRefiner.sample(look.grey, look.width, look.height, x, y)

    /**
     * True when [quad] (pixels) can be a page: convex, at least [MIN_AREA] of the picture, inside it but for a little, opposite sides
     * alike, not a sliver, and no corner sharper than 53 degrees or wider than 127.
     */
    internal fun isPlausible(quad: FloatArray, width: Int, height: Int): Boolean {
        var sign = 0
        for (i in 0 until 4) {
            val ax = quad[(i + 1) % 4 * 2] - quad[i * 2]
            val ay = quad[(i + 1) % 4 * 2 + 1] - quad[i * 2 + 1]
            val bx = quad[(i + 2) % 4 * 2] - quad[(i + 1) % 4 * 2]
            val by = quad[(i + 2) % 4 * 2 + 1] - quad[(i + 1) % 4 * 2 + 1]
            val turn = ax * by - ay * bx
            if (abs(turn) < 1e-6f) return false
            val s = if (turn > 0f) 1 else -1
            if (sign == 0)
                sign = s
            else if (s != sign)
                return false
        }
        if (area(quad) < MIN_AREA * width * height) return false
        for (i in 0 until 4) {
            val x = quad[i * 2]
            val y = quad[i * 2 + 1]
            if (x < -OUTSIDE * width || x > (1 + OUTSIDE) * width || y < -OUTSIDE * height || y > (1 + OUTSIDE) * height) return false
        }
        val l = FloatArray(4) { sideLength(quad, it) }
        if (min(l[0], l[2]) < MIN_LIKE * max(l[0], l[2]) || min(l[1], l[3]) < MIN_LIKE * max(l[1], l[3])) return false
        val w = (l[0] + l[2]) / 2f
        val h = (l[1] + l[3]) / 2f
        if (max(w, h) > MAX_SLIVER * min(w, h)) return false
        for (i in 0 until 4) {
            val px = quad[(i + 3) % 4 * 2] - quad[i * 2]
            val py = quad[(i + 3) % 4 * 2 + 1] - quad[i * 2 + 1]
            val nx = quad[(i + 1) % 4 * 2] - quad[i * 2]
            val ny = quad[(i + 1) % 4 * 2 + 1] - quad[i * 2 + 1]
            if (abs(px * nx + py * ny) / (hypot(px, py) * hypot(nx, ny) + 1e-9f) > MAX_CORNER_COS) return false
        }
        return true
    }

    private fun sideLength(quad: FloatArray, side: Int): Float = hypot(
        quad[(side + 1) % 4 * 2] - quad[side * 2],
        quad[(side + 1) % 4 * 2 + 1] - quad[side * 2 + 1],
    )

    private fun area(quad: FloatArray): Float {
        var sum = 0f
        for (i in 0 until 4) {
            val j = (i + 1) % 4
            sum += quad[i * 2] * quad[j * 2 + 1] - quad[j * 2] * quad[i * 2 + 1]
        }
        return abs(sum) / 2f
    }

    /**
     * What the colour picture says about outlines, as six numbers ([of]) whose weighted difference is how much better one outline
     * is than another ([gain]). The picture is turned into Lab once, here, and only for the stills that need it.
     */
    class Evidence(colour: StillColour) {
        val width = colour.width
        val height = colour.height
        private val l = FloatArray(width * height)
        private val a = FloatArray(width * height)
        private val b = FloatArray(width * height)

        init {
            for (i in 0 until width * height) {
                val c = colour.argb[i]
                val lab = lab(
                    c shr StillColour.RED and StillColour.BYTE, c shr StillColour.GREEN and StillColour.BYTE,
                    c and StillColour.BYTE,
                )
                l[i] = lab[0]
                a[i] = lab[1]
                b[i] = lab[2]
            }
            blur(l)
            blur(a)
            blur(b)
        }

        private fun blur(plane: FloatArray) {
            val radius = kotlin.math.ceil(BLUR_RADII * BLUR_SIGMA).toInt()
            val kernel = FloatArray(2 * radius + 1) {
                exp(-((it - radius) * (it - radius)) / (2 * BLUR_SIGMA * BLUR_SIGMA)).toFloat()
            }
            val total = kernel.sum()
            for (i in kernel.indices) kernel[i] /= total
            val across = FloatArray(width * height)
            for (y in 0 until height) {
                val row = y * width
                for (x in 0 until width) {
                    var sum = 0f
                    for (k in -radius..radius) sum += kernel[k + radius] * plane[row + (x + k).coerceIn(0, width - 1)]
                    across[row + x] = sum
                }
            }
            for (y in 0 until height) {
                for (x in 0 until width) {
                    var sum = 0f
                    for (k in -radius..radius) sum += kernel[k + radius] * across[(y + k).coerceIn(0, height - 1) * width + x]
                    plane[y * width + x] = sum
                }
            }
        }

        /**
         * The evidence for [quad] (x, y pairs in pixels of this picture): the share of its sides' places with a colour step, the same
         * for its weakest side, the gradient energy along its axes inside it, the plausibility of the focal length its corners
         * imply, the log of its share of the picture, and how many corners lie on the picture's border. Null for a side too short.
         */
        fun of(quad: FloatArray): FloatArray? {
            val cx = (quad[0] + quad[2] + quad[4] + quad[6]) / 4f
            val cy = (quad[1] + quad[3] + quad[5] + quad[7]) / 4f
            var total = 0f
            var weakest = 1f
            for (side in 0 until 4) {
                val share = colourSupport(quad, side, cx, cy) ?: return null
                total += share
                weakest = min(weakest, share)
            }
            var border = 0
            for (i in 0 until 4) {
                val x = quad[i * 2]
                val y = quad[i * 2 + 1]
                if (x < BORDER * width || x > (1 - BORDER) * width || y < BORDER * height || y > (1 - BORDER) * height) border++
            }
            val covers = max(area(quad) / (width * height), MIN_SHARE)
            return floatArrayOf(total / 4f, weakest, axisEnergy(quad), focalPlausibility(quad, width, height), ln(covers), border.toFloat())
        }

        private fun colourSupport(quad: FloatArray, side: Int, cx: Float, cy: Float): Float? {
            val ax = quad[side * 2]
            val ay = quad[side * 2 + 1]
            val dx = quad[(side + 1) % 4 * 2] - ax
            val dy = quad[(side + 1) % 4 * 2 + 1] - ay
            val length = hypot(dx, dy)
            if (length < MIN_SIDE) return null
            var nx = -dy / length
            var ny = dx / length
            if ((cx - (ax + dx / 2)) * nx + (cy - (ay + dy / 2)) * ny < 0f) {
                nx = -nx
                ny = -ny
            }
            var hits = 0
            for (k in 0 until STATIONS) {
                val t = EDGE_FIRST + EDGE_SPAN * (k + 0.5f) / STATIONS
                val bx = ax + t * dx
                val by = ay + t * dy
                if (!(bx > 2f && bx < width - 3f && by > 2f && by < height - 3f)) continue
                val dl = pair(l, bx, by, nx, ny)
                val da = pair(a, bx, by, nx, ny)
                val db = pair(b, bx, by, nx, ny)
                if (sqrt(dl * dl + da * da + db * db) >= COLOUR_STEP) hits++
            }
            return hits.toFloat() / STATIONS
        }

        /** The plane's mean 3 and 6 pixels inside the side less its mean 3 and 6 pixels outside. */
        private fun pair(plane: FloatArray, x: Float, y: Float, nx: Float, ny: Float): Float {
            val inner = QuadRefiner.sample(plane, width, height, x + NEAR * nx, y + NEAR * ny) +
                QuadRefiner.sample(plane, width, height, x + 2 * NEAR * nx, y + 2 * NEAR * ny)
            val outer = QuadRefiner.sample(plane, width, height, x - NEAR * nx, y - NEAR * ny) +
                QuadRefiner.sample(plane, width, height, x - 2 * NEAR * nx, y - 2 * NEAR * ny)
            return (inner - outer) / 2f
        }

        /**
         * The share of the gradient energy inside [quad], rectified to [AXIS_EDGE] pixels, that lies within [AXIS_DEGREES] of the
         * outline's axes: a page's text and rules run along its edges, and they do not run along an outline that is not the page.
         */
        private fun axisEnergy(quad: FloatArray): Float {
            val w = (sideLength(quad, 0) + sideLength(quad, 2)) / 2f
            val h = (sideLength(quad, 1) + sideLength(quad, 3)) / 2f
            val scale = AXIS_EDGE / max(max(w, h), 1f)
            val outW = max(AXIS_SMALLEST, (w * scale).toInt())
            val outH = max(AXIS_SMALLEST, (h * scale).toInt())
            val m = Homography(quad)
            val picture = FloatArray(outW * outH)
            for (v in 0 until outH) {
                for (u in 0 until outW) {
                    m.map(u.toFloat() / outW, v.toFloat() / outH) { x, y ->
                        picture[v * outW + u] = QuadRefiner.sample(l, width, height, x, y)
                    }
                }
            }
            var along = 0.0
            var all = 1e-6
            for (y in AXIS_MARGIN until outH - AXIS_MARGIN) {
                for (x in AXIS_MARGIN until outW - AXIS_MARGIN) {
                    val i = y * outW + x
                    val gx = picture[i - outW + 1] + 2 * picture[i + 1] + picture[i + outW + 1] -
                        picture[i - outW - 1] - 2 * picture[i - 1] - picture[i + outW - 1]
                    val gy = picture[i + outW - 1] + 2 * picture[i + outW] + picture[i + outW + 1] -
                        picture[i - outW - 1] - 2 * picture[i - outW] - picture[i - outW + 1]
                    val energy = gx.toDouble() * gx + gy.toDouble() * gy
                    all += energy
                    val angle = abs(Math.toDegrees(atan2(gy.toDouble(), gx.toDouble()))) % QUARTER
                    if (min(angle, QUARTER - angle) < AXIS_DEGREES) along += energy
                }
            }
            return (along / all).toFloat()
        }
    }

    /** The evidence's weights over each number's spread, fitted on the training photographs (`final_fit.py`). */
    private val WEIGHTS = floatArrayOf(
        (2.1982890603925327 / 0.15125883299614482).toFloat(),
        (0.8526809614340924 / 0.3176034427572895).toFloat(),
        (1.2457894145414288 / 0.12843742045697815).toFloat(),
        (0.35371040067341764 / 0.406073352162576).toFloat(),
        (2.6839502106539745 / 0.6183958402118157).toFloat(),
        (0.2240252490323416 / 0.26681016094704074).toFloat(),
    )

    /** How much better [offer]'s evidence is than [outline]'s; an offer replaces the outline above [SWITCH_MARGIN]. */
    fun gain(offer: FloatArray, outline: FloatArray): Float =
        WEIGHTS.indices.sumOf { (WEIGHTS[it] * (offer[it] - outline[it])).toDouble() }.toFloat()

    /** The map from the unit square to a quad: (0, 0) to corner 0, (1, 0) to corner 1, (1, 1) to corner 2, (0, 1) to corner 3. */
    private class Homography(q: FloatArray) {
        private val a: Float
        private val b: Float
        private val c = q[0]
        private val d: Float
        private val e: Float
        private val f = q[1]
        private val g: Float
        private val h: Float

        init {
            val dx1 = q[2] - q[4]
            val dx2 = q[6] - q[4]
            val sx = q[0] - q[2] + q[4] - q[6]
            val dy1 = q[3] - q[5]
            val dy2 = q[7] - q[5]
            val sy = q[1] - q[3] + q[5] - q[7]
            val den = dx1 * dy2 - dx2 * dy1
            g = if (abs(den) < 1e-9f) 0f else (sx * dy2 - dx2 * sy) / den
            h = if (abs(den) < 1e-9f) 0f else (dx1 * sy - sx * dy1) / den
            a = q[2] - q[0] + g * q[2]
            b = q[6] - q[0] + h * q[6]
            d = q[3] - q[1] + g * q[3]
            e = q[7] - q[1] + h * q[7]
        }

        inline fun map(s: Float, t: Float, to: (Float, Float) -> Unit) {
            val w = g * s + h * t + 1f
            to((a * s + b * t + c) / w, (d * s + e * t + f) / w)
        }
    }

    /**
     * 1 when the focal length the corners imply (Zhang and He, as `PerspectiveGeometry` recovers it) is within a factor of 1.5 of the
     * picture's long edge, as a phone's is, falling away outside it; 0.5 when the corners cannot say; 0 when they imply none.
     */
    internal fun focalPlausibility(quad: FloatArray, width: Int, height: Int): Float {
        val cx = width / 2.0
        val cy = height / 2.0
        val m1 = doubleArrayOf(quad[0] - cx, quad[1] - cy, 1.0)
        val m2 = doubleArrayOf(quad[2] - cx, quad[3] - cy, 1.0)
        val m3 = doubleArrayOf(quad[6] - cx, quad[7] - cy, 1.0)
        val m4 = doubleArrayOf(quad[4] - cx, quad[5] - cy, 1.0)
        val k2d = dot(crossOf(m2, m4), m3)
        val k3d = dot(crossOf(m3, m4), m2)
        if (abs(k2d) < NEAR_ZERO || abs(k3d) < NEAR_ZERO) return UNSAID
        val k2 = dot(crossOf(m1, m4), m3) / k2d
        val k3 = dot(crossOf(m1, m4), m2) / k3d
        if (abs(k2 - 1) < FLAT && abs(k3 - 1) < FLAT) return UNSAID
        val n2 = DoubleArray(3) { k2 * m2[it] - m1[it] }
        val n3 = DoubleArray(3) { k3 * m3[it] - m1[it] }
        val den = n2[2] * n3[2]
        if (abs(den) < NEAR_ZERO) return UNSAID
        val squared = -(n2[0] * n3[0] + n2[1] * n3[1]) / den
        if (squared <= 0) return 0f
        val ratio = sqrt(squared) / max(width, height)
        return exp(-max(0.0, abs(ln(ratio)) - FOCAL_SLACK)).toFloat()
    }

    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    private fun crossOf(a: DoubleArray, b: DoubleArray) =
        doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])

    /** sRGB 0-255 to CIE Lab (D65): L 0-100, a and b about -100 to 100. */
    internal fun lab(r: Int, g: Int, b: Int): FloatArray {
        val lr = linear(r)
        val lg = linear(g)
        val lb = linear(b)
        val x = (0.412453 * lr + 0.357580 * lg + 0.180423 * lb) / WHITE_X
        val y = 0.212671 * lr + 0.715160 * lg + 0.072169 * lb
        val z = (0.019334 * lr + 0.119193 * lg + 0.950227 * lb) / WHITE_Z
        val fx = labF(x)
        val fy = labF(y)
        val fz = labF(z)
        val l = if (y > LAB_EDGE) 116.0 * cbrt(y) - 16.0 else 903.3 * y
        return floatArrayOf(l.toFloat(), (500.0 * (fx - fy)).toFloat(), (200.0 * (fy - fz)).toFloat())
    }

    private fun linear(v: Int): Double {
        val c = v / 255.0
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun labF(v: Double) = if (v > LAB_EDGE) cbrt(v) else 7.787 * v + 16.0 / 116.0

    private const val MIN_SIDE = 10f
    private const val MIN_PLACES = 8
    private const val SIDE_FIRST = 0.06f
    private const val SIDE_SPAN = 0.88f
    private const val EDGE_FIRST = 0.08f
    private const val EDGE_SPAN = 0.84f
    private const val COLOUR_STEP = 6f
    private const val NEAR = 3f
    private const val HALF_TURN = 180f
    private const val QUARTER = 90.0
    private const val AXIS_EDGE = 160f
    private const val AXIS_SMALLEST = 16
    private const val AXIS_MARGIN = 4
    private const val AXIS_DEGREES = 4.0
    private const val BLUR_RADII = 3.0
    private const val BORDER = 0.01f
    private const val MIN_SHARE = 1e-3f
    private const val MIN_AREA = 0.03f
    private const val OUTSIDE = 0.05f
    private const val MIN_LIKE = 0.4f
    private const val MAX_SLIVER = 3.6f
    private const val MAX_CORNER_COS = 0.6f
    private const val NEAR_ZERO = 1e-9
    private const val UNSAID = 0.5f
    private const val FLAT = 0.02
    private const val FOCAL_SLACK = 0.4
    private const val WHITE_X = 0.950456
    private const val WHITE_Z = 1.088754
    private const val LAB_EDGE = 0.008856
}

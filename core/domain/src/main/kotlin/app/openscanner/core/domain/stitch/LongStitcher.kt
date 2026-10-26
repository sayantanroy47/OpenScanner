// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stitch

import app.openscanner.engine.imaging.PixelImage
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Joins overlapping photographs of one long page into a single tall picture (M1 1.18-02, FR-CAP-025).
 *
 * A till roll or a long banner does not fit in one frame, so the person takes it in overlapping pieces, top to bottom. This
 * finds, for each pair of neighbouring pieces, how much of the lower one repeats the bottom of the upper one and whether
 * the camera drifted sideways between them, and lays the pieces end to end with the repeated part blended once.
 *
 * ## The method
 *
 * The plan names feature matching (ORB) and a vertical-constrained homography. The pieces here are shifted copies of one flat
 * thing, taken from one stand, so the transform is a **translation** (a row offset and a few columns of drift), and a
 * translation is found by comparing the pictures directly: for each candidate overlap the two strips are laid on each other and
 * the mean difference of their grey values is measured. That is searched coarsely on a small copy of each piece and refined at
 * full size. A join is accepted only if its best match is clearly better than any other (a till roll repeats its own lines,
 * and a poor guess would duplicate or drop a line), and if the match is good in absolute terms.
 *
 * Where a piece is darker or lighter than its neighbour (a shadow, the camera adjusting exposure), the lower piece's overlap is
 * brought to the upper one's average before blending, so the seam is not a band.
 *
 * It does not correct perspective or rotation between pieces. A frame taken at a noticeably different angle will not match
 * and the join is refused, which is the right answer for a result that would otherwise be wrong.
 */
object LongStitcher {
    /** Why a stitch was not made. */
    enum class Failure { TOO_FEW_PIECES, NO_OVERLAP_FOUND, AMBIGUOUS_OVERLAP }

    /** The outcome: a picture, or the reason there is none and the join (0-based, between piece n and n + 1) that failed. */
    sealed interface Result {
        /** What every join's search saw, for tests and the log; it belongs to this stitch, unlike [LongStitcher.diagnostics]. */
        val diagnostics: String

        class Joined(val image: PixelImage, val overlaps: List<Int>, override val diagnostics: String = "") : Result

        class Refused(val reason: Failure, val join: Int, override val diagnostics: String = "") : Result
    }

    /**
     * For the log: what the last search saw, in whichever stitch ran last. Two stitches at once overwrite each other here, so
     * anything that must describe one stitch reads [Result.diagnostics] instead.
     */
    @Volatile
    var diagnostics: String = ""
        private set

    /**
     * Joins [pieces], top to bottom. [hints] is, for each join, where the text says the overlap is (rows of the lower piece,
     * [TextOverlap]), or null: a join the pixels cannot decide between several places is made at the place the text names,
     * if the pixels match there too.
     */
    fun stitch(pieces: List<PixelImage>, hints: List<Int?> = emptyList()): Result {
        if (pieces.size < 2) return Result.Refused(Failure.TOO_FEW_PIECES, 0)
        val width = pieces.first().width
        val same = pieces.map { if (it.width == width) it else resizeToWidth(it, width) }
        val joins = ArrayList<Join>()
        val notes = ArrayList<String>()
        // Each inner piece is the lower half of one join and the upper half of the next: its grey plane is made once for both.
        val greys = Greys()
        for (i in 0 until same.size - 1) {
            // The text's overlap is in rows of the piece as it came; the piece may have been brought to the first's width.
            val scale = same[i + 1].height.toFloat() / pieces[i + 1].height
            val hint = hints.getOrNull(i)?.let { (it * scale).roundToInt() }
            when (val found = findJoin(same[i], same[i + 1], hint, notes, greys)) {
                is Found.Join -> joins += found.join
                is Found.Nothing -> return Result.Refused(Failure.NO_OVERLAP_FOUND, i, notes.joinToString(" | "))
                is Found.Unsure -> return Result.Refused(Failure.AMBIGUOUS_OVERLAP, i, notes.joinToString(" | "))
            }
        }
        return Result.Joined(compose(same, joins), joins.map { it.overlap }, notes.joinToString(" | "))
    }

    /** The grey plane of the last piece asked for, kept so the next join can reuse it as its upper piece's. */
    private class Greys {
        private var image: PixelImage? = null
        private var plane: ByteArray? = null

        fun of(target: PixelImage): ByteArray {
            val kept = plane
            if (kept != null && image === target) return kept
            return LongStitcher.grey(target).also {
                image = target
                plane = it
            }
        }
    }

    /** Where piece B sits against piece A: [overlap] rows of A's bottom are B's top, and B is [dx] columns to the right. */
    private class Join(val overlap: Int, val dx: Int)

    private sealed interface Found {
        class Join(val join: LongStitcher.Join) : Found

        data object Nothing : Found

        data object Unsure : Found
    }

    // ---- finding a join --------------------------------------------------------------------------------------------

    /** One candidate overlap, measured at full size. */
    private class Candidate(val overlap: Int, val dx: Int, val cost: Double, val signal: Double)

    private fun findJoin(
        a: PixelImage,
        b: PixelImage,
        hint: Int?,
        notes: MutableList<String>,
        greys: Greys,
    ): Found {
        val scale = max(1, a.width / SEARCH_WIDTH)
        val small = SearchPlane.of(a, scale)
        val other = SearchPlane.of(b, scale)
        val maxOverlap = (min(small.height, other.height) * MAX_OVERLAP_SHARE).toInt()
        val minOverlap = max(MIN_OVERLAP_ROWS, (min(small.height, other.height) * MIN_OVERLAP_SHARE).toInt())
        if (maxOverlap <= minOverlap) return Found.Nothing

        // Coarse: every overlap and every small drift, on the small copies. This only ranks: a small picture is a blur of
        // the real one and its costs are not exact, so the few best are measured again at full size before anything is decided.
        val costs = DoubleArray(maxOverlap + 1) { Double.MAX_VALUE }
        val signals = DoubleArray(maxOverlap + 1)
        val drifts = IntArray(maxOverlap + 1)
        for (overlap in minOverlap..maxOverlap) {
            var best = Double.MAX_VALUE
            var bestDx = 0
            var bestSignal = 0.0
            for (dx in -MAX_DRIFT_SMALL..MAX_DRIFT_SMALL) {
                val cost = small.difference(other, overlap, dx)
                if (cost < best) {
                    best = cost
                    bestDx = dx
                    bestSignal = small.signal
                }
            }
            costs[overlap] = best
            signals[overlap] = bestSignal
            drifts[overlap] = bestDx
        }
        // Only a strip with something in it can be matched: a stretch of blank paper fits blank paper at every offset, and
        // would crowd the real candidates out of the few that are looked at closely.
        val picks = ArrayList<Int>()
        val inked = (minOverlap..maxOverlap).filter { signals[it] >= MIN_SIGNAL && costs[it] != Double.MAX_VALUE }
        for (overlap in inked.sortedBy { costs[it] }) {
            if (picks.none { abs(it - overlap) <= SEPARATION_ROWS }) picks += overlap
            if (picks.size == CANDIDATES) break
        }
        if (picks.isEmpty()) return Found.Nothing

        // Fine: each candidate, at full size, over the few pixels the small picture could not tell apart.
        val grayA = greys.of(a)
        val grayB = greys.of(b)
        val background = backgroundOf(grayA)
        val reach = scale + 2
        val measured = picks.mapNotNull { pick ->
            var best: Candidate? = null
            for (overlap in (pick * scale - reach)..(pick * scale + reach)) {
                if (overlap < MIN_OVERLAP_ROWS || overlap > min(a.height, b.height) - 1) continue
                for (dx in (drifts[pick] * scale - reach)..(drifts[pick] * scale + reach)) {
                    val found =
                        fullDifference(grayA, a.width, a.height, grayB, b.width, b.height, overlap, dx, background)
                            ?: continue
                    if (best == null || found.cost < best.cost) best = found
                }
            }
            best
        }.filter { it.signal >= MIN_SIGNAL }.sortedBy { it.cost }
        val winner = measured.firstOrNull() ?: return Found.Nothing
        val note = "best=${winner.cost} at=${winner.overlap} signal=${winner.signal} " +
            "rivals=${measured.drop(1).map { "${it.overlap}:${"%.2f".format(it.cost)}" }} scale=$scale"
        notes += note
        diagnostics = note
        // A real match is nearly exact; a coincidence on a mostly blank strip costs about as much as the signal itself.
        if (winner.cost > MAX_FINE_COST || winner.cost > winner.signal * MAX_COST_SHARE) return Found.Nothing
        // The runner-up, somewhere else, must be clearly worse: several times the cost of the winner and by a margin that is
        // not noise. A roll of lines that all begin alike makes a shifted overlap fairly good but never nearly as good as the
        // true one; a roll of identical lines makes them equal, which is exactly the case to refuse.
        val rival = measured.drop(1).firstOrNull { abs(it.overlap - winner.overlap) > reach * 2 }
        if (rival != null && rival.cost < max(winner.cost * RIVAL_RATIO, winner.cost + MIN_MARGIN)) {
            // Several places fit. The text may say which: the candidate it points at is taken if the pixels agree there.
            val tolerance = max(HINT_ROWS, (min(a.height, b.height) * HINT_SHARE).toInt())
            val named = hint?.let { h ->
                measured.firstOrNull { abs(it.overlap - h) <= tolerance }
                    ?: nearHint(a, b, grayA, grayB, background, h, reach)
            }
            val good = named != null && named.cost <= MAX_FINE_COST && named.cost <= named.signal * MAX_COST_SHARE
            return if (good) Found.Join(Join(named.overlap, named.dx)) else Found.Unsure
        }
        return Found.Join(Join(winner.overlap, winner.dx))
    }

    /** The best match within a few rows of the overlap the text named, measured at full size; null when there is none. */
    private fun nearHint(
        a: PixelImage,
        b: PixelImage,
        grayA: ByteArray,
        grayB: ByteArray,
        background: Int,
        hint: Int,
        reach: Int,
    ): Candidate? {
        var best: Candidate? = null
        for (overlap in (hint - HINT_ROWS)..(hint + HINT_ROWS)) {
            if (overlap < MIN_OVERLAP_ROWS || overlap > min(a.height, b.height) - 1) continue
            for (dx in -reach..reach) {
                val found = fullDifference(grayA, a.width, a.height, grayB, b.width, b.height, overlap, dx, background)
                    ?: continue
                if (found.signal >= MIN_SIGNAL && (best == null || found.cost < best.cost)) best = found
            }
        }
        return best
    }

    /** A piece as a small grey plane the search can afford to try every overlap on. */
    private class SearchPlane(val width: Int, val height: Int, val grey: ByteArray) {
        /** The grey of the paper: the middle of the picture's values, which ink and shadow sit either side of. */
        val background: Int = run {
            val histogram = IntArray(256)
            for (value in grey) histogram[value.toInt() and 0xFF]++
            var seen = 0
            var level = 0
            while (level < 255 && seen + histogram[level] < grey.size / 2) seen += histogram[level++]
            level
        }

        /** How much there was to compare in the last [difference]: the mean distance of this plane's strip from the paper. */
        var signal: Double = 0.0
            private set

        /**
         * The mean absolute difference between the bottom [overlap] rows of this plane and the top [overlap] rows of [b], with
         * [b] moved [dx] columns right, over the middle of the picture (the edges are where drift leaves nothing to compare).
         * [signal] is left holding how far from the paper the compared strip is: a match of two blank strips costs nothing
         * and means nothing, so a cost is only worth as much as the signal it was measured against.
         */
        fun difference(b: SearchPlane, overlap: Int, dx: Int): Double {
            val from = max(EDGE_COLUMNS, EDGE_COLUMNS + dx)
            val to = min(width, b.width) - EDGE_COLUMNS + min(0, dx)
            if (to - from < MIN_COLUMNS) return Double.MAX_VALUE
            val top = height - overlap
            // Exposure first: how much brighter this strip is than the other, so a piece taken a stop darker still matches.
            var difference = 0L
            var count = 0
            for (r in 0 until overlap step ROW_STEP) {
                val rowA = (top + r) * width
                val rowB = r * b.width
                for (x in from until to) {
                    difference += (grey[rowA + x].toInt() and 0xFF) - (b.grey[rowB + x - dx].toInt() and 0xFF)
                    count++
                }
            }
            if (count == 0) return Double.MAX_VALUE
            val bias = difference.toDouble() / count
            var sum = 0.0
            var ink = 0L
            for (r in 0 until overlap step ROW_STEP) {
                val rowA = (top + r) * width
                val rowB = r * b.width
                for (x in from until to) {
                    val av = grey[rowA + x].toInt() and 0xFF
                    val bv = b.grey[rowB + x - dx].toInt() and 0xFF
                    sum += abs(av - bv - bias)
                    ink += abs(av - background)
                }
            }
            signal = ink.toDouble() / count
            return sum / count
        }

        companion object {
            private const val EDGE_COLUMNS = 6
            private const val MIN_COLUMNS = 24
            private const val ROW_STEP = 2

            fun of(image: PixelImage, scale: Int): SearchPlane {
                val w = max(1, image.width / scale)
                val h = max(1, image.height / scale)
                val out = ByteArray(w * h)
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        var sum = 0
                        var count = 0
                        for (sy in y * scale until min(image.height, (y + 1) * scale)) {
                            for (sx in x * scale until min(image.width, (x + 1) * scale)) {
                                sum += image.grey(sx, sy)
                                count++
                            }
                        }
                        out[y * w + x] = (if (count == 0) 255 else sum / count).toByte()
                    }
                }
                return SearchPlane(w, h, out)
            }
        }
    }

    private fun grey(image: PixelImage): ByteArray {
        val out = ByteArray(image.width * image.height)
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                out[y * image.width + x] =
                    image.grey(x, y).toByte()
            }
        }
        return out
    }

    /** The grey of the paper: the middle of the picture's values. */
    private fun backgroundOf(grey: ByteArray): Int {
        val histogram = IntArray(256)
        for (value in grey) histogram[value.toInt() and 0xFF]++
        var seen = 0
        var level = 0
        while (level < 255 && seen + histogram[level] < grey.size / 2) seen += histogram[level++]
        return level
    }

    /**
     * The full-size version of [SearchPlane.difference], over a sample of the rows and columns, with the same allowance for
     * exposure; null when the pictures leave too little to compare. The signal is how far the strip is from the paper.
     */
    private fun fullDifference(
        a: ByteArray, aw: Int, ah: Int,
        b: ByteArray, bw: Int, bh: Int,
        overlap: Int, dx: Int, background: Int,
    ): Candidate? {
        val edge = max(8, aw / 30)
        val from = max(edge, edge + dx)
        val to = min(aw, bw) - edge + min(0, dx)
        if (to - from < 24 || overlap > ah || overlap > bh) return null
        val top = ah - overlap
        val rowStep = max(1, overlap / FINE_ROWS)
        val colStep = max(1, (to - from) / FINE_COLUMNS)
        var difference = 0L
        var count = 0
        var r = 0
        while (r < overlap) {
            val rowA = (top + r) * aw
            val rowB = r * bw
            var x = from
            while (x < to) {
                difference += (a[rowA + x].toInt() and 0xFF) - (b[rowB + x - dx].toInt() and 0xFF)
                count++
                x += colStep
            }
            r += rowStep
        }
        if (count == 0) return null
        val bias = difference.toDouble() / count
        var sum = 0.0
        var ink = 0L
        r = 0
        while (r < overlap) {
            val rowA = (top + r) * aw
            val rowB = r * bw
            var x = from
            while (x < to) {
                val av = a[rowA + x].toInt() and 0xFF
                sum += abs(av - (b[rowB + x - dx].toInt() and 0xFF) - bias)
                ink += abs(av - background)
                x += colStep
            }
            r += rowStep
        }
        return Candidate(overlap, dx, sum / count, ink.toDouble() / count)
    }

    // ---- laying the pieces down ------------------------------------------------------------------------------------

    private fun compose(pieces: List<PixelImage>, joins: List<Join>): PixelImage {
        val width = pieces.first().width
        val total = pieces.sumOf { it.height } - joins.sumOf { it.overlap }
        val out = PixelImage(width, total, ByteArray(width * total * PixelImage.CHANNELS))
        // The first piece, as it is.
        for (r in 0 until pieces[0].height) blendRow(out, r, pieces[0], r, 0, 1f, 0f)
        var placedUntil = pieces[0].height
        for (i in 1 until pieces.size) {
            val join = joins[i - 1]
            val piece = pieces[i]
            val top = placedUntil - join.overlap
            // How much brighter the part of the upper piece under this one is than this piece's own top: the lower piece is
            // moved by that much before it is blended in, so a change of exposure between frames leaves no band.
            val bias = overlapBias(out, piece, top, join.overlap, join.dx)
            // The overlap is a ramp from the upper piece to the lower, the rest of the piece is laid on as it is.
            for (r in 0 until piece.height) {
                val y = top + r
                if (y >= total) break
                val alpha = if (r < join.overlap) (r + 0.5f) / join.overlap else 1f
                blendRow(out, y, piece, r, join.dx, alpha, bias)
            }
            placedUntil = top + piece.height
        }
        return out
    }

    private fun overlapBias(out: PixelImage, piece: PixelImage, top: Int, overlap: Int, dx: Int): Float {
        var upper = 0L
        var lower = 0L
        var count = 0
        for (r in 0 until overlap step max(1, overlap / BIAS_ROWS)) {
            for (x in max(0, dx) until min(out.width, piece.width + dx) step BIAS_COLUMN_STEP) {
                upper += out.grey(x, top + r)
                lower += piece.grey(x - dx, r)
                count++
            }
        }
        if (count == 0) return 0f
        val bias = (upper - lower).toFloat() / count
        return if (abs(bias) > MAX_BIAS) 0f else bias
    }

    /** Row [srcRow] of [piece], moved [dx] columns right and brightened by [bias], over row [y] of [out] at weight [alpha]. */
    private fun blendRow(out: PixelImage, y: Int, piece: PixelImage, srcRow: Int, dx: Int, alpha: Float, bias: Float) {
        for (x in 0 until out.width) {
            val sx = (x - dx).coerceIn(0, piece.width - 1)
            val r = (piece.red(sx, srcRow) + bias).coerceIn(0f, 255f)
            val g = (piece.green(sx, srcRow) + bias).coerceIn(0f, 255f)
            val b = (piece.blue(sx, srcRow) + bias).coerceIn(0f, 255f)
            if (alpha >= 1f) {
                out.set(x, y, r.roundToInt(), g.roundToInt(), b.roundToInt())
            } else {
                out.set(
                    x, y,
                    (out.red(x, y) * (1 - alpha) + r * alpha).roundToInt(),
                    (out.green(x, y) * (1 - alpha) + g * alpha).roundToInt(),
                    (out.blue(x, y) * (1 - alpha) + b * alpha).roundToInt(),
                )
            }
        }
    }

    private fun resizeToWidth(image: PixelImage, width: Int): PixelImage {
        val height = max(1, (image.height.toLong() * width / image.width).toInt())
        val out = PixelImage(width, height, ByteArray(width * height * PixelImage.CHANNELS))
        for (y in 0 until height) {
            val sy = min(image.height - 1f, y * (image.height - 1f) / max(1, height - 1))
            val y0 = sy.toInt()
            val y1 = min(image.height - 1, y0 + 1)
            val fy = sy - y0
            val rgb = image.rgb
            val row0 = y0 * image.width
            val row1 = y1 * image.width
            val target = out.rgb
            for (x in 0 until width) {
                val sx = min(image.width - 1f, x * (image.width - 1f) / max(1, width - 1))
                val x0 = sx.toInt()
                val x1 = min(image.width - 1, x0 + 1)
                val fx = sx - x0
                // Each channel read straight from the array: a local function over function references cost closures and boxed
                // arguments for every pixel.
                val p00 = (row0 + x0) * PixelImage.CHANNELS
                val p10 = (row0 + x1) * PixelImage.CHANNELS
                val p01 = (row1 + x0) * PixelImage.CHANNELS
                val p11 = (row1 + x1) * PixelImage.CHANNELS
                val at = (y * width + x) * PixelImage.CHANNELS
                for (c in 0 until PixelImage.CHANNELS) {
                    val upper = (rgb[p00 + c].toInt() and 0xFF) * (1 - fx) + (rgb[p10 + c].toInt() and 0xFF) * fx
                    val lower = (rgb[p01 + c].toInt() and 0xFF) * (1 - fx) + (rgb[p11 + c].toInt() and 0xFF) * fx
                    target[at + c] = (upper * (1 - fy) + lower * fy + 0.5f).toInt().coerceIn(0, 255).toByte()
                }
            }
        }
        return out
    }

    private const val SEARCH_WIDTH = 200

    /** How far from the text's overlap a pixel candidate may be and still be the one it names. */
    private const val HINT_ROWS = 12
    private const val HINT_SHARE = 0.03f
    private const val CANDIDATES = 6
    private const val SEPARATION_ROWS = 4
    private const val MIN_OVERLAP_ROWS = 6
    private const val MIN_OVERLAP_SHARE = 0.04f
    private const val MAX_OVERLAP_SHARE = 0.55f
    private const val MAX_DRIFT_SMALL = 3
    private const val MIN_SIGNAL = 5.0
    private const val MAX_COST_SHARE = 0.4
    private const val MAX_FINE_COST = 30.0
    private const val MIN_MARGIN = 1.5
    private const val RIVAL_RATIO = 3.0
    private const val FINE_ROWS = 160
    private const val FINE_COLUMNS = 220
    private const val BIAS_ROWS = 40
    private const val BIAS_COLUMN_STEP = 6
    private const val MAX_BIAS = 40f
}

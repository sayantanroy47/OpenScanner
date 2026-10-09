// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import app.openscanner.engine.imaging.PixelImage
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Straightens the lines of text on a curved page (M1 1.17-03, FR-CAP-024).
 *
 * A book that lies open does not lie flat: the page bows near the gutter, and its lines of text bow with it. This operation is
 * the classical, model-free way to undo that. It takes **two curves**, one for the top line of text and one for the bottom, each
 * a parabola described by how far it bows from straight (as a share of the page's height); every line between them is taken to
 * bow by the matching share, and the picture is resampled so the curves become straight.
 *
 * The curves are either given (`manual`: the two handles in the review screen) or **found** (`auto`): [CurveEstimator] looks at
 * where the ink of the first and last lines of text sits across the page. If it cannot find two curves it trusts, or finds the
 * page already straight, the picture is returned as it was - a wrong dewarp is worse than none.
 *
 * ## What it is not
 *
 * It does not model the page as a surface. A learned dewarper (UVDoc and its like) predicts a full two-dimensional mapping and
 * handles perspective, a page curled at a corner and text that is not in lines; this handles the common case of a flat-ish
 * page with a bowed gutter, in a fraction of the time and with nothing to download. The spike for a learned model, which the
 * plan names first, was not carried out (DEFERRALS section 8), and this is the fallback the plan names second.
 *
 * ## Parameters
 *
 * - `mode`: `auto` or `manual`.
 * - `top`, `bottom`: how far the top and the bottom line bow, as a fraction of the picture's height, positive when the middle
 *   of the line is lower than its ends. Used when `mode` is `manual`; ignored by `auto`.
 * - `apex`: where along the width the bow is deepest, 0 to 1 (0.5 is the middle; a page bound at its left has it near 0.3).
 */
class DewarpOp : RecipeOpHandler {
    override val schema: OpSchema = SCHEMA

    override val engineVersion: String = ENGINE_VERSION

    override fun apply(image: PixelImage, parameters: OpParameters, context: OpContext): PixelImage {
        val curves = if (parameters.choice(MODE) == AUTO) {
            CurveEstimator.estimate(image)
        } else {
            PageCurves(parameters.float(TOP), parameters.float(BOTTOM), parameters.float(APEX))
        } ?: return image
        if (abs(curves.top) < MIN_BOW && abs(curves.bottom) < MIN_BOW) return image
        return flatten(image, curves)
    }

    companion object {
        const val ID = app.openscanner.core.model.RecipeOpIds.DEWARP
        const val MODE = "mode"
        const val AUTO = "auto"
        const val MANUAL = "manual"
        const val TOP = "top"
        const val BOTTOM = "bottom"
        const val APEX = "apex"
        const val ENGINE_VERSION = "dewarp-curves-1"
        const val MAX_BOW = 0.2f
        private const val MIN_BOW = 0.003f

        val SCHEMA = OpSchema(
            id = ID,
            version = 1,
            params = listOf(
                OpParam.ChoiceParam(MODE, listOf(AUTO, MANUAL), AUTO),
                OpParam.FloatParam(TOP, 0f, -MAX_BOW, MAX_BOW),
                OpParam.FloatParam(BOTTOM, 0f, -MAX_BOW, MAX_BOW),
                OpParam.FloatParam(APEX, 0.5f, 0.15f, 0.85f),
            ),
        )

        /** How far a line bowing by 1 has moved at fraction [u] across the width, with its deepest point at [apex]. */
        fun shape(u: Float, apex: Float): Float {
            // u raised to a power that sends the apex to the middle, then the parabola 4v(1-v): zero at both ends, one at the apex.
            val g = ln(0.5f) / ln(apex.coerceIn(0.05f, 0.95f))
            val v = Math.pow(u.coerceIn(0f, 1f).toDouble(), g.toDouble()).toFloat()
            return 4f * v * (1f - v)
        }

        /** [image] resampled so a line that bowed by [curves] is straight. */
        fun flatten(image: PixelImage, curves: PageCurves): PixelImage {
            val w = image.width
            val h = image.height
            val channels = PixelImage.CHANNELS
            val source = image.rgb
            val out = ByteArray(w * h * channels)
            val rows = (h - 1).coerceAtLeast(1).toFloat()
            // The picture is only moved up and down, never sideways, so every column is a straight interpolation between
            // two rows of the same column: the loop is indexing and arithmetic, with nothing allocated in it.
            for (x in 0 until w) {
                val u = if (w > 1) x / (w - 1f) else 0f
                val bow = shape(u, curves.apex)
                val top = curves.top * h * bow
                val bottom = (h - 1) + curves.bottom * h * bow
                val step = (bottom - top) / rows
                var sy = top
                for (y in 0 until h) {
                    val cy = if (sy < 0f)
                        0f
                    else if (sy > h - 1f)
                        h - 1f
                    else
                        sy
                    val y0 = cy.toInt()
                    val y1 = if (y0 + 1 < h) y0 + 1 else y0
                    val fy = cy - y0
                    val a = (y0 * w + x) * channels
                    val c = (y1 * w + x) * channels
                    val o = (y * w + x) * channels
                    for (k in 0 until channels) {
                        val upper = source[a + k].toInt() and 0xFF
                        val lower = source[c + k].toInt() and 0xFF
                        out[o + k] = (upper + (lower - upper) * fy + 0.5f).toInt().toByte()
                    }
                    sy += step
                }
            }
            return PixelImage(w, h, out)
        }
    }
}

/** How far the first and the last line of text bow, as fractions of the picture's height, and where the bow is deepest. */
data class PageCurves(val top: Float, val bottom: Float, val apex: Float = 0.5f)

/**
 * Finds the two curves in a picture of a page (M1 1.17-03).
 *
 * The picture is shrunk to a few hundred pixels, made black and white against its own local brightness (so a shadowed gutter
 * is not "ink"), and cut into narrow vertical strips. In each strip the lines of text show as peaks in the rows' ink; the peaks
 * of neighbouring strips that are close enough in height are the same line, and following them across the page gives each line
 * as a track. Only a track that crosses most of the page is a line to judge by: a short last line, a heading or a page number
 * is not. The first and the last of those are the two curves, and a parabola is fitted to each, setting aside the strips that
 * disagree. The curve is trusted only when the parabola explains the track.
 */
object CurveEstimator {
    private const val WORK_WIDTH = 480
    private const val STRIPS = 28
    private const val BOX = 21
    private const val MIN_COVERAGE = 0.6f
    private const val PEAK_SHARE = 0.3f
    private const val MATCH_DISTANCE = 0.02f
    private const val MAX_RESIDUAL = 0.35f

    fun estimate(image: PixelImage): PageCurves? {
        val scale = min(1f, WORK_WIDTH / image.width.toFloat())
        val width = (image.width * scale).toInt().coerceAtLeast(STRIPS * 2)
        val height = (image.height * scale).toInt().coerceAtLeast(STRIPS * 2)
        val grey = shrink(image, width, height)
        val ink = binarise(grey, width, height)
        val tracks = ArrayList<ArrayList<Pair<Float, Float>>>()
        val open = ArrayList<ArrayList<Pair<Float, Float>>>()
        for (strip in 0 until STRIPS) {
            val x0 = strip * width / STRIPS
            val x1 = (strip + 1) * width / STRIPS
            val u = (strip + 0.5f) / STRIPS
            val peaks = linePeaks(ink, width, height, x0, x1)
            val stillOpen = ArrayList<ArrayList<Pair<Float, Float>>>()
            val taken = BooleanArray(peaks.size)
            for (track in open) {
                val last = track.last().second
                val nearest = peaks.indices.filter { !taken[it] }.minByOrNull { abs(peaks[it] - last) }
                if (nearest != null && abs(peaks[nearest] - last) <= MATCH_DISTANCE) {
                    taken[nearest] = true
                    track += u to peaks[nearest]
                    stillOpen += track
                }
            }
            peaks.forEachIndexed { i, y ->
                if (!taken[i]) {
                    val track = arrayListOf(u to y)
                    tracks += track
                    stillOpen += track
                }
            }
            open.clear()
            open.addAll(stillOpen)
        }
        val full = tracks.filter { it.size >= STRIPS * MIN_COVERAGE }
            .sortedBy { track -> track.map { it.second }.average() }
        if (full.isEmpty()) return null
        val top = fit(full.first()) ?: return null
        val bottom = fit(full.last()) ?: return null
        // Both curves share one apex in the model; the deeper bow decides where it is.
        val apex = if (abs(top.bow) >= abs(bottom.bow)) top.apex else bottom.apex
        return PageCurves(top.bow, bottom.bow, apex.coerceIn(0.15f, 0.85f))
    }

    /** The rows, as fractions of the height, where a line of text has its middle in the strip [x0, x1). */
    private fun linePeaks(ink: BooleanArray, width: Int, height: Int, x0: Int, x1: Int): List<Float> {
        val profile = IntArray(height)
        for (y in 0 until height) {
            var count = 0
            for (x in x0 until x1) if (ink[y * width + x]) count++
            profile[y] = count
        }
        val smooth = IntArray(height) { y -> (max(0, y - 2)..min(height - 1, y + 2)).sumOf { profile[it] } }
        val peak = smooth.max()
        if (peak < (x1 - x0)) return emptyList()
        val limit = peak * PEAK_SHARE
        val reach = max(3, height / 60)
        val found = ArrayList<Float>()
        var y = 0
        while (y < height) {
            if (smooth[y] >= limit) {
                // The run of rows above the limit is one line; its middle is where the line is.
                var end = y
                while (end + 1 < height && smooth[end + 1] >= limit) end++
                if (end - y + 1 >= 2) found += ((y + end) / 2f + 0.5f) / height
                y = end + reach
            } else {
                y++
            }
        }
        return found
    }

    /** A fitted parabola's bow (the deviation from its chord at the deepest point) and where that point is. */
    private class Fit(val bow: Float, val apex: Float)

    private fun fit(points: List<Pair<Float, Float>>): Fit? {
        var used = points
        var coefficients: DoubleArray? = null
        repeat(REFITS) {
            coefficients = leastSquares(used) ?: return null
            val c = coefficients!!
            val residuals = used.map { (u, y) -> abs(y - c[0] - c[1] * u - c[2] * u * u) }
            val limit = residuals.sorted()[(residuals.size * KEEP_SHARE).toInt().coerceAtMost(residuals.size - 1)]
            used = used.filterIndexed { i, _ -> residuals[i] <= limit }
            if (used.size < MIN_POINTS) return null
        }
        val c = leastSquares(used) ?: return null
        val squares = used.sumOf { (u, y) -> sq(y - c[0] - c[1] * u - c[2] * u * u) }
        val rms = kotlin.math.sqrt(squares / used.size).toFloat()
        // y = c0 + c1 u + c2 u^2: the chord joins u=0 and u=1; the deviation from it is c2 (u^2 - u), deepest in the middle.
        val bow = (c[2] * -0.25).toFloat()
        // How good the fit is, against how much there is to explain: a straight page has no bow and passes either way.
        if (abs(bow) > MIN_BOW_TO_JUDGE && rms > abs(bow) * MAX_RESIDUAL) return null
        // The deepest point of a parabola is its vertex, but a bowed line is better described by the chord deviation, whose
        // deepest point is always the middle; the apex only shifts when the bow is lopsided, which the vertex shows.
        val vertex = if (abs(c[2]) < EPSILON) 0.5f else (-c[1] / (2 * c[2])).toFloat()
        return Fit(bow, vertex.coerceIn(0.15f, 0.85f))
    }

    private fun leastSquares(points: List<Pair<Float, Float>>): DoubleArray? {
        // The normal equations for y = c0 + c1 u + c2 u^2, solved by Cramer's rule: three unknowns need nothing heavier.
        var s0 = 0.0
        var s1 = 0.0
        var s2 = 0.0
        var s3 = 0.0
        var s4 = 0.0
        var t0 = 0.0
        var t1 = 0.0
        var t2 = 0.0
        for ((u, y) in points) {
            val x = u.toDouble()
            s0 += 1.0
            s1 += x
            s2 += x * x
            s3 += x * x * x
            s4 += x * x * x * x
            t0 += y
            t1 += x * y
            t2 += x * x * y
        }
        val det = det3(s0, s1, s2, s1, s2, s3, s2, s3, s4)
        if (abs(det) < EPSILON) return null
        return doubleArrayOf(
            det3(t0, s1, s2, t1, s2, s3, t2, s3, s4) / det,
            det3(s0, t0, s2, s1, t1, s3, s2, t2, s4) / det,
            det3(s0, s1, t0, s1, s2, t1, s2, s3, t2) / det,
        )
    }

    private fun det3(
        a: Double, b: Double, c: Double,
        d: Double, e: Double, f: Double,
        g: Double, h: Double, i: Double,
    ): Double = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)

    private fun sq(x: Double) = x * x

    /** [image] as grey at [width] x [height], by averaging the pixels each new pixel covers. */
    private fun shrink(image: PixelImage, width: Int, height: Int): IntArray {
        val out = IntArray(width * height)
        for (y in 0 until height) {
            val y0 = y * image.height / height
            val y1 = max(y0 + 1, (y + 1) * image.height / height)
            for (x in 0 until width) {
                val x0 = x * image.width / width
                val x1 = max(x0 + 1, (x + 1) * image.width / width)
                var sum = 0
                var count = 0
                for (sy in y0 until min(y1, image.height)) {
                    for (sx in x0 until min(x1, image.width)) {
                        sum += image.grey(sx, sy)
                        count++
                    }
                }
                out[y * width + x] = if (count == 0) 255 else sum / count
            }
        }
        return out
    }

    /** True where a pixel is clearly darker than the average of the box around it. */
    private fun binarise(grey: IntArray, width: Int, height: Int): BooleanArray {
        val integral = LongArray((width + 1) * (height + 1))
        for (y in 0 until height) {
            var row = 0L
            for (x in 0 until width) {
                row += grey[y * width + x]
                integral[(y + 1) * (width + 1) + x + 1] = integral[y * (width + 1) + x + 1] + row
            }
        }
        val half = BOX / 2
        val out = BooleanArray(width * height)
        for (y in 0 until height) {
            val y0 = max(0, y - half)
            val y1 = min(height, y + half + 1)
            for (x in 0 until width) {
                val x0 = max(0, x - half)
                val x1 = min(width, x + half + 1)
                val area = (x1 - x0) * (y1 - y0)
                val sum = integral[y1 * (width + 1) + x1] - integral[y0 * (width + 1) + x1] -
                    integral[y1 * (width + 1) + x0] + integral[y0 * (width + 1) + x0]
                out[y * width + x] = grey[y * width + x] * area < sum * DARKER
            }
        }
        return out
    }

    private const val DARKER = 0.82
    private const val REFITS = 3
    private const val KEEP_SHARE = 0.8
    private const val MIN_POINTS = 8
    private const val EPSILON = 1e-9
    private const val MIN_BOW_TO_JUDGE = 0.004f
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr

import app.openscanner.core.model.Point
import kotlin.math.abs

/**
 * The picture a page's text was placed on: its crop and its quarter turn (A3-010).
 *
 * A word's box is a place on a picture, and the picture changes when the person crops or turns the page. A correction is
 * the person's own text, so it is kept across that change, and its boxes are carried over by [OcrFrameMapping], which needs
 * to know the picture the boxes were placed on. Only the two geometric steps of a render are described here. A result whose
 * picture also went through a straightening or a paper composition has no frame, and its words lose their places instead.
 */
data class OcrFrame(
    /** The crop's corners as fractions of the upright original: top-left, top-right, bottom-right, bottom-left. Null for the whole frame. */
    val corners: List<Point>?,
    /** The quarter turn applied after the crop, clockwise: 0, 90, 180 or 270. */
    val rotation: Int,
) {
    init {
        require(rotation == 0 || rotation == 90 || rotation == 180 || rotation == 270) {
            "A turn is 0, 90, 180 or 270 degrees, got $rotation"
        }
        require(corners == null || corners.size == 4) { "A crop has four corners, got ${corners?.size}" }
    }
}

/**
 * Carries a point from one picture of a page to another picture of the same page (A3-010).
 *
 * A picture is the upright original cropped to a quad and then turned. The crop is a projective map from the unit square to
 * the quad, and the turn is one of four exact rotations, so the whole change is one 3 x 3 matrix in fractions of the picture.
 * Coordinates are row-major: `[a, b, c, d, e, f, g, h, i]` maps `(x, y)` to `((a x + b y + c) / w, (d x + e y + f) / w)` with
 * `w = g x + h y + i`.
 */
object OcrFrameMapping {
    /**
     * The mapping from points of the picture [from] to points of the picture [to], or null when either frame is degenerate.
     * The function returns null for a point the mapping cannot place (behind the picture's projection); a point outside the
     * unit square is returned as it falls, and the caller decides whether a box that far out is still on the picture.
     */
    fun between(from: OcrFrame, to: OcrFrame): ((Point) -> Point?)? {
        val fromPicture = forward(from) ?: return null
        val fromInverse = inverse(fromPicture) ?: return null
        val toPicture = forward(to) ?: return null
        val matrix = multiply(toPicture, fromInverse)
        return { point -> applyTo(matrix, point) }
    }

    /** From the upright original to the picture: warp the crop onto the unit square, then turn it. */
    private fun forward(frame: OcrFrame): DoubleArray? {
        val warp = frame.corners?.let { squareToQuad(it) ?: return null } ?: identity()
        val warpInverse = inverse(warp) ?: return null
        return multiply(turn(frame.rotation), warpInverse)
    }

    /** Heckbert's projective map from the unit square (0,0), (1,0), (1,1), (0,1) to the quad's corners, in that order. */
    private fun squareToQuad(corners: List<Point>): DoubleArray? {
        val x0 = corners[0].x.toDouble()
        val y0 = corners[0].y.toDouble()
        val x1 = corners[1].x.toDouble()
        val y1 = corners[1].y.toDouble()
        val x2 = corners[2].x.toDouble()
        val y2 = corners[2].y.toDouble()
        val x3 = corners[3].x.toDouble()
        val y3 = corners[3].y.toDouble()
        val dx1 = x1 - x2
        val dx2 = x3 - x2
        val dy1 = y1 - y2
        val dy2 = y3 - y2
        val sx = x0 - x1 + x2 - x3
        val sy = y0 - y1 + y2 - y3
        val denominator = dx1 * dy2 - dx2 * dy1
        if (abs(denominator) < EPSILON) return null
        val g = (sx * dy2 - dx2 * sy) / denominator
        val h = (dx1 * sy - sx * dy1) / denominator
        return doubleArrayOf(
            x1 - x0 + g * x1, x3 - x0 + h * x3, x0,
            y1 - y0 + g * y1, y3 - y0 + h * y3, y0,
            g, h, 1.0,
        )
    }

    /** The exact quarter turn, clockwise on the screen: `(x, y)` becomes `(1 - y, x)` for a quarter. */
    private fun turn(degrees: Int): DoubleArray = when (degrees) {
        90 -> doubleArrayOf(0.0, -1.0, 1.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0)
        180 -> doubleArrayOf(-1.0, 0.0, 1.0, 0.0, -1.0, 1.0, 0.0, 0.0, 1.0)
        270 -> doubleArrayOf(0.0, 1.0, 0.0, -1.0, 0.0, 1.0, 0.0, 0.0, 1.0)
        else -> identity()
    }

    private fun identity(): DoubleArray = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)

    private fun inverse(m: DoubleArray): DoubleArray? {
        val a = m[0]
        val b = m[1]
        val c = m[2]
        val d = m[3]
        val e = m[4]
        val f = m[5]
        val g = m[6]
        val h = m[7]
        val i = m[8]
        val determinant = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        if (abs(determinant) < EPSILON) return null
        return doubleArrayOf(
            (e * i - f * h) / determinant, (c * h - b * i) / determinant, (b * f - c * e) / determinant,
            (f * g - d * i) / determinant, (a * i - c * g) / determinant, (c * d - a * f) / determinant,
            (d * h - e * g) / determinant, (b * g - a * h) / determinant, (a * e - b * d) / determinant,
        )
    }

    private fun multiply(p: DoubleArray, q: DoubleArray): DoubleArray {
        val out = DoubleArray(9)
        for (row in 0 until 3) {
            for (column in 0 until 3) {
                var sum = 0.0
                for (k in 0 until 3) sum += p[row * 3 + k] * q[k * 3 + column]
                out[row * 3 + column] = sum
            }
        }
        return out
    }

    private fun applyTo(m: DoubleArray, point: Point): Point? {
        val x = point.x.toDouble()
        val y = point.y.toDouble()
        val w = m[6] * x + m[7] * y + m[8]
        if (abs(w) < EPSILON) return null
        val u = (m[0] * x + m[1] * y + m[2]) / w
        val v = (m[3] * x + m[4] * y + m[5]) / w
        if (!u.isFinite() || !v.isFinite()) return null
        return Point(u.toFloat(), v.toFloat())
    }

    private const val EPSILON = 1e-12
}

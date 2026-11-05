// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Quad
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * The true shape of a page photographed at an angle (M1 1.5-08).
 *
 * A rectangle seen in perspective is a quadrilateral whose sides do not measure what the page measures: the near edge
 * is longer than the far one, and averaging opposite sides (the usual shortcut) makes a tall A4 come out a little
 * wide whenever the phone is tilted. The camera is a pinhole, though, and a rectangle's right angles are enough to
 * recover both the focal length and the rectangle's real aspect ratio from four points in one picture. This is the
 * construction of Zhang and He, "Whiteboard scanning and image enhancement" (2007).
 */
object PerspectiveGeometry {
    /**
     * The width over the height of the rectangle whose corners are [quad], in a picture of [imageWidth] by
     * [imageHeight] pixels. The principal point is taken as the picture's centre, which is right to within a few
     * percent for a phone camera and is what the method assumes when the calibration is unknown.
     *
     * When the page is nearly square-on the focal length cannot be recovered (the construction divides by something
     * close to zero), and the answer falls back to the average of opposite sides, which is then accurate anyway.
     *
     * [focalPx], the camera's focal length in pixels of this picture, replaces the one recovered from the corners when it
     * is known (from `CameraCharacteristics` or the photo's EXIF). Measured on SmartDoc's A4 pages with good corners, that
     * takes the median shape error from 1.7 % to 0.4 % (`audit/S1.md`); it must be right to about 5 %, or it does worse.
     */
    fun estimateAspect(quad: Quad, imageWidth: Int, imageHeight: Int, focalPx: Double? = null): Float {
        val cx = imageWidth / 2.0
        val cy = imageHeight / 2.0
        // m1 top-left, m2 top-right, m3 bottom-left, m4 bottom-right, centred on the principal point.
        val m1 = doubleArrayOf(quad.topLeft.x * imageWidth - cx, quad.topLeft.y * imageHeight - cy, 1.0)
        val m2 = doubleArrayOf(quad.topRight.x * imageWidth - cx, quad.topRight.y * imageHeight - cy, 1.0)
        val m3 = doubleArrayOf(quad.bottomLeft.x * imageWidth - cx, quad.bottomLeft.y * imageHeight - cy, 1.0)
        val m4 = doubleArrayOf(quad.bottomRight.x * imageWidth - cx, quad.bottomRight.y * imageHeight - cy, 1.0)
        val simple = simpleAspect(m1, m2, m3, m4)

        val k2Den = dot(cross(m2, m4), m3)
        val k3Den = dot(cross(m3, m4), m2)
        if (abs(k2Den) < EPSILON || abs(k3Den) < EPSILON) return simple
        val k2 = dot(cross(m1, m4), m3) / k2Den
        val k3 = dot(cross(m1, m4), m2) / k3Den

        val n2 = doubleArrayOf(k2 * m2[0] - m1[0], k2 * m2[1] - m1[1], k2 - 1.0)
        val n3 = doubleArrayOf(k3 * m3[0] - m1[0], k3 * m3[1] - m1[1], k3 - 1.0)
        val denominator = n2[2] * n3[2]
        val f = if (focalPx != null && focalPx > 0.0) {
            focalPx
        } else {
            // A side parallel to the picture (the phone tipped straight back) gives no focal length: the typical one is taken.
            val fSquared = if (abs(denominator) < EPSILON) Double.NaN else -(n2[0] * n3[0] + n2[1] * n3[1]) / denominator
            recoveredFocal(fSquared, maxOf(imageWidth, imageHeight).toDouble())
        }

        val widthSquared = (n2[0] / f) * (n2[0] / f) + (n2[1] / f) * (n2[1] / f) + n2[2] * n2[2]
        val heightSquared = (n3[0] / f) * (n3[0] / f) + (n3[1] / f) * (n3[1] / f) + n3[2] * n3[2]
        if (heightSquared <= 0.0) return simple
        val aspect = sqrt(widthSquared / heightSquared).toFloat()
        if (aspect.isNaN()) return simple
        // The construction amplifies corner error, so the recovered shape is held within [MAX_CORRECTION] of the sides'
        // average. That bound was 8 %, on the belief that a steep tilt moves the side average by under 5 %; measured on
        // SmartDoc's A4 pages photographed at real angles it moves it by 15 % at the median, and the 8 % bound left those
        // pages 5.9 % out of shape at the median. At 25 % the median is 1.7 % there and no worse on Mendeley's photographs
        // (1.2 %), including pages whose corners are off (`audit/S1.md`, approach 3).
        return aspect.coerceIn(simple / MAX_CORRECTION, simple * MAX_CORRECTION)
    }

    /**
     * The focal length the corners give ([fSquared] is its square), or [PRIOR_FOCAL] of [longEdge] when they give none a phone
     * could have: no real focal length at all, or one outside [MIN_FOCAL]..[MAX_FOCAL] of the long edge. Near square-on the corners
     * barely constrain it, and a corner a pixel off then sends it anywhere; the side average it fell back to before was itself 5 to
     * 15 % off on a tilted page. Measured on S1's held-out photographs through the app's chain (`audit3/S7.md`), pages more than 5 %
     * out of shape went from 19.4 % to 14.4 % on SmartDoc (11 fixed, none broken) and from 34.6 % to 27.8 % on Mendeley. A phone's
     * main camera lies between 0.7 and 0.9 of the long edge; the two cameras in those sets are both near 0.85, and a prior of 0.75
     * gained about as much there.
     */
    private fun recoveredFocal(fSquared: Double, longEdge: Double): Double {
        if (fSquared.isNaN() || fSquared <= 0.0) return PRIOR_FOCAL * longEdge
        val f = sqrt(fSquared)
        return if (f < MIN_FOCAL * longEdge || f > MAX_FOCAL * longEdge) PRIOR_FOCAL * longEdge else f
    }

    private fun simpleAspect(m1: DoubleArray, m2: DoubleArray, m3: DoubleArray, m4: DoubleArray): Float {
        fun d(a: DoubleArray, b: DoubleArray) = hypot(a[0] - b[0], a[1] - b[1])
        val width = (d(m1, m2) + d(m3, m4)) / 2.0
        val height = (d(m1, m3) + d(m2, m4)) / 2.0
        return if (height <= 0.0) 1f else (width / height).toFloat()
    }

    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    )

    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]

    private const val EPSILON = 1e-9
    private const val MAX_CORRECTION = 1.25f

    /** The focal lengths, as shares of the picture's long edge, a phone's photograph can have ([recoveredFocal]). */
    private const val MIN_FOCAL = 0.6
    private const val MAX_FOCAL = 1.4

    /** The focal length taken when the corners give no believable one, as a share of the long edge. */
    private const val PRIOR_FOCAL = 0.8
}

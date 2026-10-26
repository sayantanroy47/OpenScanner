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
     */
    fun estimateAspect(quad: Quad, imageWidth: Int, imageHeight: Int): Float {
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
        if (abs(denominator) < EPSILON) return simple
        val fSquared = -(n2[0] * n3[0] + n2[1] * n3[1]) / denominator
        if (fSquared <= 0.0 || fSquared.isNaN()) return simple
        val f = sqrt(fSquared)

        val widthSquared = (n2[0] / f) * (n2[0] / f) + (n2[1] / f) * (n2[1] / f) + n2[2] * n2[2]
        val heightSquared = (n3[0] / f) * (n3[0] / f) + (n3[1] / f) * (n3[1] / f) + n3[2] * n3[2]
        if (heightSquared <= 0.0) return simple
        val aspect = sqrt(widthSquared / heightSquared).toFloat()
        if (aspect.isNaN()) return simple
        // The construction amplifies corner error about four times: with corners 1 % of the picture off, as a detected
        // outline often is, one page in seven came out stretched or squashed by more than 10 %, while averaging the
        // sides stayed within 4 %. Even a steep 35-degree tilt moves the side average by under 5 %, so the recovered
        // shape is used only as a correction of that size; beyond it the answer is the corners' noise, not the page.
        return aspect.coerceIn(simple / MAX_CORRECTION, simple * MAX_CORRECTION)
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
    private const val MAX_CORRECTION = 1.08f
}

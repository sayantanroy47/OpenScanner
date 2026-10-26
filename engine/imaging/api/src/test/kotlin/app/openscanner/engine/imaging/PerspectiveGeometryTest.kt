// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/**
 * A page of known shape, projected through a pinhole camera, comes back at its true aspect ratio.
 *
 * The camera is modelled exactly: a 4000 x 3000 picture, 3000 px focal length, principal point at the centre. A
 * rectangle of the stated size is turned in space, pushed away from the camera, and projected; the test hands the
 * resulting four pixel positions to the estimator and asks what shape the page was.
 */
class PerspectiveGeometryTest {
    private val width = 4000
    private val height = 3000
    private val focal = 3000.0

    private fun project(
        pageWidth: Double,
        pageHeight: Double,
        yawDeg: Double,
        pitchDeg: Double,
        rollDeg: Double,
    ): Quad {
        val corners = listOf(
            doubleArrayOf(-pageWidth / 2, -pageHeight / 2, 0.0),
            doubleArrayOf(pageWidth / 2, -pageHeight / 2, 0.0),
            doubleArrayOf(pageWidth / 2, pageHeight / 2, 0.0),
            doubleArrayOf(-pageWidth / 2, pageHeight / 2, 0.0),
        )
        val yaw = Math.toRadians(yawDeg)
        val pitch = Math.toRadians(pitchDeg)
        val roll = Math.toRadians(rollDeg)
        val points = corners.map { p ->
            // Rotate about y (yaw), x (pitch), z (roll), then place 600 mm in front of the camera.
            var x = p[0] * cos(yaw) + p[2] * sin(yaw)
            var z = -p[0] * sin(yaw) + p[2] * cos(yaw)
            var y = p[1] * cos(pitch) - z * sin(pitch)
            z = p[1] * sin(pitch) + z * cos(pitch)
            val rx = x * cos(roll) - y * sin(roll)
            val ry = x * sin(roll) + y * cos(roll)
            x = rx
            y = ry
            z += 600.0
            Point(((focal * x / z + width / 2) / width).toFloat(), ((focal * y / z + height / 2) / height).toFloat())
        }
        return Quad(points[0], points[1], points[2], points[3])
    }

    private fun aspectOf(yaw: Double, pitch: Double, roll: Double, w: Double = 210.0, h: Double = 297.0): Float =
        PerspectiveGeometry.estimateAspect(project(w, h, yaw, pitch, roll), width, height)

    @Test
    fun a_flat_on_page_is_its_own_aspect() {
        assertThat(aspectOf(0.0, 0.0, 0.0)).isWithin(0.01f).of(210f / 297f)
    }

    @Test
    fun a_page_tilted_away_still_comes_back_a_tall_a4() {
        val tilted = aspectOf(yaw = 20.0, pitch = 25.0, roll = 5.0)
        assertThat(tilted).isWithin(0.03f).of(210f / 297f)
    }

    @Test
    fun the_estimate_is_better_than_averaging_opposite_sides_when_the_tilt_is_strong() {
        val quad = project(210.0, 297.0, yawDeg = 35.0, pitchDeg = 30.0, rollDeg = 0.0)
        val corrected = PerspectiveGeometry.estimateAspect(quad, width, height)
        fun d(a: Point, b: Point) = kotlin.math.hypot((a.x - b.x) * width.toDouble(), (a.y - b.y) * height.toDouble())
        val naive = (
            (d(quad.topLeft, quad.topRight) + d(quad.bottomLeft, quad.bottomRight)) /
                (d(quad.topLeft, quad.bottomLeft) + d(quad.topRight, quad.bottomRight))
        ).toFloat()
        val truth = 210f / 297f
        assertThat(kotlin.math.abs(corrected - truth)).isLessThan(kotlin.math.abs(naive - truth))
        assertThat(corrected).isWithin(0.04f).of(truth)
    }

    @Test
    fun a_wide_page_and_a_card_keep_their_shapes() {
        assertThat(aspectOf(15.0, 20.0, 0.0, w = 297.0, h = 210.0)).isWithin(0.05f).of(297f / 210f)
        assertThat(aspectOf(10.0, 15.0, 3.0, w = 85.6, h = 54.0)).isWithin(0.06f).of(85.6f / 54f)
    }

    @Test
    fun a_degenerate_quad_does_not_divide_by_zero() {
        val collapsed = Quad(Point(0.5f, 0.5f), Point(0.5f, 0.5f), Point(0.5f, 0.5f), Point(0.5f, 0.5f))
        assertThat(PerspectiveGeometry.estimateAspect(collapsed, width, height)).isEqualTo(1f)
    }

    @Test
    fun corners_a_little_off_do_not_stretch_the_page() {
        // A detected outline is often a percent or so of the picture off. The recovered shape amplifies that error, so it
        // may only correct the sides' own aspect a little: never 10 % or more.
        val quad = project(210.0, 297.0, yawDeg = 10.0, pitchDeg = 15.0, rollDeg = 0.0)
        val shaken = Quad(
            Point(quad.topLeft.x + 0.012f, quad.topLeft.y - 0.01f),
            Point(quad.topRight.x - 0.01f, quad.topRight.y + 0.012f),
            Point(quad.bottomRight.x + 0.01f, quad.bottomRight.y - 0.012f),
            Point(quad.bottomLeft.x - 0.012f, quad.bottomLeft.y + 0.01f),
        )
        fun d(a: Point, b: Point) = kotlin.math.hypot((a.x - b.x) * width.toDouble(), (a.y - b.y) * height.toDouble())
        val sides = (
            (d(shaken.topLeft, shaken.topRight) + d(shaken.bottomLeft, shaken.bottomRight)) /
                (d(shaken.topLeft, shaken.bottomLeft) + d(shaken.topRight, shaken.bottomRight))
        ).toFloat()
        val estimated = PerspectiveGeometry.estimateAspect(shaken, width, height)
        assertThat(estimated / sides).isWithin(0.081f).of(1f)
    }
}

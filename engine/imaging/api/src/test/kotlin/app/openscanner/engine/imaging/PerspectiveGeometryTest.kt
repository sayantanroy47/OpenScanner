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
    fun a_steep_a4_comes_back_a4_where_the_old_8_percent_bound_could_not_reach() {
        // Tipped 35 degrees away and turned 10, the sides' average is 20 % off; the recovered shape is not, and the old 8 %
        // bound held it 11 % off.
        val quad = project(210.0, 297.0, yawDeg = 10.0, pitchDeg = 35.0, rollDeg = 5.0)
        fun d(a: Point, b: Point) = kotlin.math.hypot((a.x - b.x) * width.toDouble(), (a.y - b.y) * height.toDouble())
        val sides = (
            (d(quad.topLeft, quad.topRight) + d(quad.bottomLeft, quad.bottomRight)) /
                (d(quad.topLeft, quad.bottomLeft) + d(quad.topRight, quad.bottomRight))
            ).toFloat()
        val truth = 210f / 297f
        assertThat(kotlin.math.abs(sides / truth - 1f)).isGreaterThan(0.15f)
        assertThat(PerspectiveGeometry.estimateAspect(quad, width, height)).isWithin(0.01f).of(truth)
    }

    @Test
    fun a_known_focal_length_gives_the_shape_even_when_the_corners_cannot() {
        val quad = project(210.0, 297.0, yawDeg = 25.0, pitchDeg = 30.0, rollDeg = 5.0)
        assertThat(PerspectiveGeometry.estimateAspect(quad, width, height, focalPx = focal)).isWithin(0.002f).of(210f / 297f)
        // A page seen square-on says nothing about the focal length; told it, the answer is still the page.
        val flat = project(210.0, 297.0, yawDeg = 0.0, pitchDeg = 0.0, rollDeg = 0.0)
        assertThat(PerspectiveGeometry.estimateAspect(flat, width, height, focalPx = focal)).isWithin(0.01f).of(210f / 297f)
    }

    @Test
    fun corners_a_little_off_do_not_stretch_the_page() {
        // A detected outline is often a percent or so of the picture off. The recovered shape amplifies that error, so it
        // may only correct the sides' own aspect within the bound: never by 25 % or more.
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
        assertThat(estimated / sides).isWithin(0.251f).of(1f)
        // And here, where the corners are only a little off, it lands nearer the truth than the sides do.
        val truth = 210f / 297f
        assertThat(kotlin.math.abs(estimated - truth)).isAtMost(kotlin.math.abs(sides - truth) + 0.01f)
    }

    @Test
    fun corners_that_give_no_phone_focal_length_are_shaped_with_a_phones() {
        // The phone tipped straight back: the sides' vanishing point is at infinity, and a corner 8 pixels off then gives no focal
        // length at all (or an infinite one), where the side average is 10 % too wide. A typical phone's focal length (S7) is
        // within a few percent of this camera's 0.75 of the long edge, which is all a page this far from square-on needs.
        val truth = 210f / 297f
        val pitched = project(210.0, 297.0, yawDeg = 0.0, pitchDeg = 25.0, rollDeg = 0.0)
        fun shaken(dx: Float) = Quad(
            pitched.topLeft,
            pitched.topRight,
            Point(pitched.bottomRight.x + dx, pitched.bottomRight.y),
            pitched.bottomLeft,
        )
        assertThat(PerspectiveGeometry.estimateAspect(shaken(0.002f), width, height)).isWithin(0.01f).of(truth)
        assertThat(PerspectiveGeometry.estimateAspect(shaken(-0.004f), width, height)).isWithin(0.03f).of(truth)
    }
}

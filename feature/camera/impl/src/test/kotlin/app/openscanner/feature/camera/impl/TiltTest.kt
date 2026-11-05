// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

class TiltTest {
    private val g = 9.81f

    @Test
    fun a_phone_lying_flat_is_level() {
        val tilt = Tilt.fromGravity(0f, 0f, g)
        assertThat(tilt.degrees).isWithin(0.01f).of(0f)
        assertThat(tilt.isLevel).isTrue()
    }

    @Test
    fun a_phone_standing_upright_is_ninety_degrees_from_flat() {
        assertThat(Tilt.fromGravity(0f, g, 0f).degrees).isWithin(0.01f).of(90f)
    }

    @Test
    fun a_ten_degree_lean_is_ten_degrees_and_not_level() {
        val radians = Math.toRadians(10.0)
        val tilt = Tilt.fromGravity(0f, (g * Math.sin(radians)).toFloat(), (g * Math.cos(radians)).toFloat())
        assertThat(tilt.degrees).isWithin(0.05f).of(10f)
        assertThat(tilt.isLevel).isFalse()
    }

    @Test
    fun the_direction_points_to_the_low_side_of_the_screen() {
        // The sensor reads the push of the table, which is upward. A raised top edge reads a positive y, so the low side is
        // down the screen: 90 degrees, with 0 at the screen's right.
        val raisedTop = Tilt.fromGravity(0f, 3f, 9f)
        assertThat(raisedTop.directionDegrees).isWithin(0.01f).of(90f)
        // A raised right edge reads a positive x, so the low side is to the left: 180 degrees.
        val raisedRight = Tilt.fromGravity(3f, 0f, 9f)
        assertThat(raisedRight.directionDegrees).isWithin(0.01f).of(180f)
    }

    /**
     * The low side for each way the screen can be turned (A1b-020). Each row raises one edge of the phone as the person sees
     * it and expects the needle toward the opposite, low, edge of the screen (0 right, 90 down, 180 left, -90 up).
     *
     * ROTATION_90 is the phone turned a quarter counter-clockwise: its natural top is on the screen's left and its natural
     * right edge is the screen's top. ROTATION_270 is the other way: natural top on the right, natural right edge at the bottom.
     */
    @Test
    fun the_direction_is_in_the_screen_s_frame_in_every_rotation() {
        data class Row(val name: String, val x: Float, val y: Float, val rotation: Int, val expected: Float)
        val rows = listOf(
            // Portrait: raise the top (+y), the low side is down the screen.
            Row("portrait, top raised", 0f, 3f, 0, 90f),
            Row("portrait, right raised", 3f, 0f, 0, 180f),
            // Landscape, ROTATION_90. The screen's top is the natural right edge (+x): raised, the low side is down.
            Row("rotation 90, screen top raised", 3f, 0f, 1, 90f),
            // The screen's left is the natural top (+y): raised, the low side is to the right.
            Row("rotation 90, screen left raised", 0f, 3f, 1, 0f),
            // Reverse portrait, ROTATION_180: the screen's top is the natural bottom (-y).
            Row("rotation 180, screen top raised", 0f, -3f, 2, 90f),
            Row("rotation 180, screen right raised", -3f, 0f, 2, 180f),
            // Reverse landscape, ROTATION_270: the screen's top is the natural left edge (-x), its left the natural bottom.
            Row("rotation 270, screen top raised", -3f, 0f, 3, 90f),
            Row("rotation 270, screen left raised", 0f, -3f, 3, 0f),
            Row("rotation 270, screen right raised", 0f, 3f, 3, 180f),
        )
        rows.forEach { row ->
            val direction = Tilt.fromGravity(row.x, row.y, 9f, row.rotation).directionDegrees
            assertWithMessage(row.name).that(Tilt.angleBetween(direction, row.expected)).isWithin(0.01f).of(0f)
        }
    }

    @Test
    fun the_direction_is_folded_into_a_half_turn_either_way() {
        val direction = Tilt.fromGravity(0f, -3f, 9f, 3).directionDegrees

        assertThat(direction).isAtMost(180f)
        assertThat(direction).isGreaterThan(-180f)
    }

    @Test
    fun no_gravity_reading_means_flat() {
        assertThat(Tilt.fromGravity(0f, 0f, 0f)).isEqualTo(Tilt.Flat)
    }

    @Test
    fun the_level_dot_sits_in_the_centre_when_the_phone_is_flat() {
        val (x, y) = Tilt.Flat.bubbleOffset()
        assertThat(x).isWithin(1e-4f).of(0f)
        assertThat(y).isWithin(1e-4f).of(0f)
    }

    @Test
    fun the_level_dot_moves_toward_the_high_side_so_it_is_brought_back_by_lowering_that_side() {
        // The low side points right (0 degrees), so the high side is on the left: the dot sits on the left edge at 15 degrees.
        val (x, y) = Tilt(15f, 0f).bubbleOffset()
        assertThat(x).isWithin(1e-4f).of(-1f)
        assertThat(y).isWithin(1e-4f).of(0f)
    }

    @Test
    fun the_level_dot_is_half_way_to_the_edge_at_half_the_full_scale_tilt() {
        // The low side points down (90 degrees), so the dot sits above the centre, half way to the top edge at 7.5 degrees.
        val (x, y) = Tilt(7.5f, 90f).bubbleOffset()
        assertThat(x).isWithin(1e-4f).of(0f)
        assertThat(y).isWithin(1e-4f).of(-0.5f)
    }

    @Test
    fun the_level_dot_stops_at_the_edge_beyond_the_full_scale_tilt() {
        val (x, y) = Tilt(40f, 180f).bubbleOffset()
        assertThat(x).isWithin(1e-4f).of(1f)
        assertThat(y).isWithin(1e-4f).of(0f)
    }
}

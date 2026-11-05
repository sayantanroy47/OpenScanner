// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr

import app.openscanner.core.model.Point
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Carrying a point from one picture of a page to another (A3-010). The vectors were worked out independently in Python. */
class OcrFrameMappingTest {
    private val whole = OcrFrame(corners = null, rotation = 0)
    private val inner = OcrFrame(
        corners = listOf(Point(0.1f, 0.1f), Point(0.9f, 0.1f), Point(0.9f, 0.9f), Point(0.1f, 0.9f)),
        rotation = 0,
    )
    private val trapezoid = OcrFrame(
        corners = listOf(Point(0.1f, 0.2f), Point(0.8f, 0.1f), Point(0.9f, 0.9f), Point(0.2f, 0.8f)),
        rotation = 0,
    )

    private fun assertPoint(actual: Point?, x: Float, y: Float) {
        assertThat(actual).isNotNull()
        assertThat(actual!!.x).isWithin(1e-4f).of(x)
        assertThat(actual.y).isWithin(1e-4f).of(y)
    }

    @Test
    fun the_same_picture_maps_every_point_to_itself() {
        val map = OcrFrameMapping.between(inner, inner)!!

        assertPoint(map(Point(0.3f, 0.6f)), 0.3f, 0.6f)
    }

    @Test
    fun a_quarter_turn_is_clockwise_so_the_top_left_goes_to_the_top_right() {
        val map = OcrFrameMapping.between(whole, OcrFrame(corners = null, rotation = 90))!!

        assertPoint(map(Point(0.2f, 0.3f)), 0.7f, 0.2f)
    }

    @Test
    fun a_crop_moves_and_scales_the_points_it_keeps() {
        val map = OcrFrameMapping.between(whole, inner)!!

        assertPoint(map(Point(0.2f, 0.2f)), 0.125f, 0.125f)
        assertPoint(map(Point(0.5f, 0.5f)), 0.5f, 0.5f)
    }

    @Test
    fun a_point_cropped_away_falls_outside_the_new_picture_and_is_not_clamped() {
        val map = OcrFrameMapping.between(whole, inner)!!

        assertPoint(map(Point(0.05f, 0.5f)), -0.0625f, 0.5f)
    }

    @Test
    fun a_projective_crop_sends_the_corners_of_the_old_picture_to_the_new_corners() {
        val map = OcrFrameMapping.between(trapezoid, OcrFrame(corners = null, rotation = 90))!!

        // The old picture's top-left corner is the trapezoid's top-left (0.1, 0.2) in the original, which the turn puts at (1 - 0.2, 0.1).
        assertPoint(map(Point(0f, 0f)), 0.8f, 0.1f)
        assertPoint(map(Point(1f, 1f)), 0.1f, 0.9f)
    }

    @Test
    fun mapping_there_and_back_gives_the_same_point() {
        val there = OcrFrameMapping.between(whole, trapezoid)!!
        val back = OcrFrameMapping.between(trapezoid, whole)!!
        val start = Point(0.37f, 0.61f)

        val end = there(start)!!.let { back(it) }

        assertPoint(end, 0.37f, 0.61f)
    }

    @Test
    fun a_degenerate_crop_has_no_mapping() {
        val flat = OcrFrame(
            corners = listOf(Point(0.2f, 0.2f), Point(0.5f, 0.2f), Point(0.8f, 0.2f), Point(0.1f, 0.2f)),
            rotation = 0,
        )

        assertThat(OcrFrameMapping.between(whole, flat)).isNull()
    }

    @Test
    fun a_turn_must_be_a_quarter_turn() {
        val error = runCatching { OcrFrame(corners = null, rotation = 45) }.exceptionOrNull()

        assertThat(error).isInstanceOf(IllegalArgumentException::class.java)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class StillGeometryTest {
    private val tolerance = 1e-5f

    @Test
    fun an_unrotated_full_crop_is_the_whole_still() {
        val view = StillGeometry.uprightViewport(4000, 3000, 0, 0, 4000, 3000, 0)
        assertThat(view).isEqualTo(StillGeometry.FractionRect.FULL)
    }

    @Test
    fun a_portrait_phone_shows_a_landscape_sensor_turned_a_quarter() {
        // The view port keeps the middle 3000x3000 of a 4000x3000 sensor image, and the phone is upright.
        val view = StillGeometry.uprightViewport(4000, 3000, 500, 0, 3500, 3000, 90)
        assertThat(view.left).isWithin(tolerance).of(0f)
        assertThat(view.right).isWithin(tolerance).of(1f)
        assertThat(view.top).isWithin(tolerance).of(0.125f)
        assertThat(view.bottom).isWithin(tolerance).of(0.875f)
    }

    @Test
    fun all_four_rotations_keep_the_viewport_inside_the_still() {
        listOf(0, 90, 180, 270).forEach { rotation ->
            val view = StillGeometry.uprightViewport(4000, 3000, 100, 200, 3000, 2500, rotation)
            assertThat(view.left).isAtLeast(0f)
            assertThat(view.right).isAtMost(1f)
            assertThat(view.width).isGreaterThan(0f)
            assertThat(view.height).isGreaterThan(0f)
        }
    }

    @Test
    fun a_corner_of_the_crop_lands_on_the_matching_corner_after_each_turn() {
        // The crop's own top-left (raw 0.25, 0.25 of a square sensor) must end where a clockwise turn puts it.
        fun topLeftAfter(rotation: Int) = StillGeometry.uprightViewport(1000, 1000, 250, 250, 750, 750, rotation)
        assertThat(topLeftAfter(90).left).isWithin(tolerance).of(0.25f)
        assertThat(topLeftAfter(180).top).isWithin(tolerance).of(0.25f)
        assertThat(topLeftAfter(270).right).isWithin(tolerance).of(0.75f)
    }

    @Test
    fun a_quad_is_scaled_into_the_viewport() {
        val viewport = StillGeometry.FractionRect(0.2f, 0.1f, 0.8f, 0.9f)
        val detected = Quad(Point(0f, 0f), Point(1f, 0f), Point(1f, 1f), Point(0f, 1f))
        val mapped = StillGeometry.toStill(detected, viewport)
        assertThat(mapped).isEqualTo(viewport.asQuad())
        val centre = StillGeometry.toStill(
            Quad(Point(0.5f, 0.5f), Point(0.5f, 0.5f), Point(0.5f, 0.5f), Point(0.5f, 0.5f)),
            viewport,
        )
        assertThat(centre.topLeft.x).isWithin(tolerance).of(0.5f)
        assertThat(centre.topLeft.y).isWithin(tolerance).of(0.5f)
    }
}

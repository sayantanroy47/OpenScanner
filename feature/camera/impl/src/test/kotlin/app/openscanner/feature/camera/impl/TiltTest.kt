// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import com.google.common.truth.Truth.assertThat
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
    fun the_direction_follows_the_low_side_of_the_screen() {
        // The top edge is raised, so gravity pulls toward the bottom edge: down the screen, 90 degrees.
        val raisedTop = Tilt.fromGravity(0f, 3f, 9f)
        assertThat(raisedTop.directionDegrees).isWithin(0.01f).of(-90f)
        // The left edge is raised: gravity pulls to the right.
        val raisedLeft = Tilt.fromGravity(3f, 0f, 9f)
        assertThat(raisedLeft.directionDegrees).isWithin(0.01f).of(0f)
    }

    @Test
    fun no_gravity_reading_means_flat() {
        assertThat(Tilt.fromGravity(0f, 0f, 0f)).isEqualTo(Tilt.Flat)
    }
}

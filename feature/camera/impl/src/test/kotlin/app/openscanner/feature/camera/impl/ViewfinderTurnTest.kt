// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A half turn of the display keeps the viewfinder's shape, so only the rotation can say the camera must be bound again. */
class ViewfinderTurnTest {
    @Test
    fun one_landscape_to_the_other_is_a_half_turn() {
        // Surface.ROTATION_90 to ROTATION_270 and back.
        assertThat(isHalfTurn(1, 3)).isTrue()
        assertThat(isHalfTurn(3, 1)).isTrue()
    }

    @Test
    fun portrait_to_upside_down_is_a_half_turn() {
        assertThat(isHalfTurn(0, 2)).isTrue()
        assertThat(isHalfTurn(2, 0)).isTrue()
    }

    @Test
    fun a_quarter_turn_or_none_is_not_one() {
        // A quarter turn changes the view's shape, which restarts the camera by itself; counting it here would restart it twice.
        assertThat(isHalfTurn(0, 1)).isFalse()
        assertThat(isHalfTurn(3, 0)).isFalse()
        assertThat(isHalfTurn(2, 2)).isFalse()
    }
}

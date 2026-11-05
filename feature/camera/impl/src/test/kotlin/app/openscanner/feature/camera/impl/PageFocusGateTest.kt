// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PageFocusGateTest {
    @Test
    fun the_page_asks_for_its_focus_once_per_lock() {
        val gate = PageFocusGate()

        assertThat(gate.onLocked()).isTrue()
        assertThat(gate.onLocked()).isFalse()
        assertThat(gate.onLocked()).isFalse()
    }

    @Test
    fun losing_the_lock_lets_the_next_lock_ask_again() {
        val gate = PageFocusGate()
        gate.onLocked()

        gate.onUnlocked()

        assertThat(gate.onLocked()).isTrue()
    }

    @Test
    fun a_tap_by_hand_takes_the_focus_for_the_rest_of_the_lock() {
        val gate = PageFocusGate()

        gate.onManualFocus()

        assertThat(gate.onLocked()).isFalse()
        gate.onUnlocked()
        assertThat(gate.onLocked()).isTrue()
    }

    @Test
    fun a_settled_focus_lets_the_shot_go_at_once() {
        val gate = PageFocusGate()

        assertThat(gate.mayShoot(nowMillis = 1_000L, settled = true)).isTrue()
    }

    @Test
    fun a_shot_waits_for_an_unsettled_focus_until_the_cap_from_when_it_was_due() {
        val gate = PageFocusGate(capMillis = 1_200L)

        assertThat(gate.mayShoot(nowMillis = 1_500L, settled = false)).isFalse()
        assertThat(gate.mayShoot(nowMillis = 2_600L, settled = false)).isFalse()
        assertThat(gate.mayShoot(nowMillis = 2_700L, settled = false)).isTrue()
    }

    @Test
    fun the_focus_settling_during_the_wait_releases_the_shot_before_the_cap() {
        val gate = PageFocusGate(capMillis = 1_200L)
        gate.mayShoot(nowMillis = 1_500L, settled = false)

        assertThat(gate.mayShoot(nowMillis = 1_800L, settled = true)).isTrue()
    }

    @Test
    fun a_shot_taken_starts_the_next_wait_afresh() {
        val gate = PageFocusGate(capMillis = 1_200L)
        gate.mayShoot(nowMillis = 1_500L, settled = false)
        gate.onShot()

        assertThat(gate.mayShoot(nowMillis = 9_000L, settled = false)).isFalse()
        assertThat(gate.mayShoot(nowMillis = 10_200L, settled = false)).isTrue()
    }

    @Test
    fun losing_the_lock_forgets_a_shot_that_was_waiting() {
        val gate = PageFocusGate(capMillis = 1_200L)
        gate.onLocked()
        gate.mayShoot(nowMillis = 1_500L, settled = false)

        gate.onUnlocked()
        gate.onLocked()

        assertThat(gate.mayShoot(nowMillis = 9_000L, settled = false)).isFalse()
    }
}

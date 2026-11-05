// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Single-page auto-capture takes the sharpest frame at the end of its window (G-007). */
class DwellPeakTest {
    private val window = 1_500L

    @Test
    fun nothing_is_taken_before_the_window_ends_and_an_even_focus_is_taken_when_it_does() {
        val peak = DwellPeak()

        assertThat(peak.onFrame(0, window, 100f)).isFalse()
        assertThat(peak.onFrame(1_400, window, 100f)).isFalse()
        assertThat(peak.onFrame(1_500, window, 100f)).isTrue()
    }

    @Test
    fun a_softer_frame_at_the_window_end_waits_for_one_as_sharp_as_the_best_of_the_last_half_second() {
        val peak = DwellPeak()
        peak.onFrame(1_100, window, 200f)

        assertThat(peak.onFrame(1_500, window, 150f)).isFalse()
        assertThat(peak.onFrame(1_570, window, 195f)).isTrue()
    }

    @Test
    fun a_sharp_frame_from_early_in_the_window_does_not_set_the_bar() {
        val peak = DwellPeak()
        peak.onFrame(200, window, 500f)

        assertThat(peak.onFrame(1_500, window, 100f)).isTrue()
    }

    @Test
    fun the_shot_waits_at_most_the_grace_after_the_window() {
        val peak = DwellPeak()
        peak.onFrame(1_200, window, 300f)

        assertThat(peak.onFrame(1_600, window, 100f)).isFalse()
        assertThat(peak.onFrame(1_800, window, 100f)).isTrue()
    }

    @Test
    fun a_page_that_stops_being_ready_starts_the_bar_again() {
        val peak = DwellPeak()
        peak.onFrame(1_200, window, 300f)
        peak.onFrame(-1, window, 0f)

        peak.onFrame(1_200, window, 100f)
        assertThat(peak.onFrame(1_500, window, 100f)).isTrue()
    }
}

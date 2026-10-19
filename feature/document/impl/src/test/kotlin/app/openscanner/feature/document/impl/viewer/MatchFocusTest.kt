// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl.viewer

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MatchFocusTest {
    /** A 1000 x 2000 box holding an A-ish page of aspect 0.5, which fills it exactly. */
    private val box = IntSize(1000, 2000)

    @Test
    fun a_match_at_the_centre_needs_no_pan() {
        val focus = matchFocus(box, aspect = 0.5f, centerX = 0.5f, centerY = 0.5f, scale = 2f)
        assertThat(focus.x).isWithin(0.01f).of(0f)
        assertThat(focus.y).isWithin(0.01f).of(0f)
    }

    @Test
    fun a_match_off_centre_is_pulled_to_the_middle() {
        // 0.25 across is 250 px left of centre; at 2x it sits 500 px left, so the pan is +500 (inside the 500 limit).
        val focus = matchFocus(box, aspect = 0.5f, centerX = 0.25f, centerY = 0.6f, scale = 2f)
        assertThat(focus.x).isWithin(0.01f).of(500f)
        assertThat(focus.y).isWithin(0.01f).of(-400f)
    }

    @Test
    fun a_match_in_the_corner_stops_at_the_edge() {
        val focus = matchFocus(box, aspect = 0.5f, centerX = 0f, centerY = 1f, scale = 2f)
        assertThat(focus).isEqualTo(Offset(500f, -1000f))
    }

    @Test
    fun a_wide_page_is_letterboxed_and_measured_on_its_own_height() {
        // Aspect 2 in a 1000 x 2000 box: the page is 1000 x 500, so 0.9 down is 200 px below centre.
        val focus = matchFocus(box, aspect = 2f, centerX = 0.5f, centerY = 0.9f, scale = 2f)
        assertThat(focus.y).isWithin(0.01f).of(-400f)
    }
}

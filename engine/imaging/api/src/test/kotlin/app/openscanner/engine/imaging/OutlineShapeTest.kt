// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Which outlines can be a page (S7): pages at an angle and long receipts can; slivers, crossed outlines and specks cannot. */
class OutlineShapeTest {
    private fun quad(vararg xy: Float) = Quad(Point(xy[0], xy[1]), Point(xy[2], xy[3]), Point(xy[4], xy[5]), Point(xy[6], xy[7]))

    @Test
    fun d5s_shadow_sliver_is_not_a_page() {
        // The outline the app found on shadow_hand_b (963 x 1280): its corners bunched along a shadow's edge on the right.
        val sliver = quad(0.8381f, 0.1516f, 0.904f, 0.1521f, 0.8959f, 0.5541f, 0.6872f, 0.4276f)
        assertThat(OutlineShape.isPlausible(sliver, 963, 1280)).isFalse()
    }

    @Test
    fun pages_at_an_angle_and_a_long_receipt_are_pages() {
        // D5's six photographs as the chain outlines them (25 on a rug, 812 a leaflet turned 35 degrees), in 720 x 1280 or 1280 x 960.
        assertThat(OutlineShape.isPlausible(quad(0.0629f, 0.4609f, 0.7263f, 0.4241f, 0.9277f, 0.7298f, 0.1972f, 0.8601f), 720, 1280))
            .isTrue()
        assertThat(OutlineShape.isPlausible(quad(0.2561f, 0.5336f, 0.5933f, 0.136f, 0.7538f, 0.3662f, 0.3975f, 0.7744f), 1280, 960))
            .isTrue()
        // A receipt six times longer than wide, square-on.
        assertThat(OutlineShape.isPlausible(quad(0.45f, 0.05f, 0.55f, 0.05f, 0.55f, 0.95f, 0.45f, 0.95f), 720, 1280)).isTrue()
        // A page seen steeply: its near corners at about 70 degrees.
        assertThat(OutlineShape.isPlausible(quad(0.35f, 0.2f, 0.65f, 0.2f, 0.85f, 0.8f, 0.15f, 0.8f), 1000, 1000)).isTrue()
    }

    @Test
    fun crossed_flat_and_tiny_outlines_are_not_pages() {
        // Two corners swapped: the outline crosses itself.
        assertThat(OutlineShape.isPlausible(quad(0.2f, 0.2f, 0.8f, 0.8f, 0.8f, 0.2f, 0.2f, 0.8f), 1000, 1000)).isFalse()
        // Three corners on one line.
        assertThat(OutlineShape.isPlausible(quad(0.2f, 0.2f, 0.5f, 0.2f, 0.8f, 0.2f, 0.5f, 0.8f), 1000, 1000)).isFalse()
        // A speck: 0.2 % of the picture.
        assertThat(OutlineShape.isPlausible(quad(0.5f, 0.5f, 0.545f, 0.5f, 0.545f, 0.545f, 0.5f, 0.545f), 1000, 1000)).isFalse()
        // A kite whose sharp corner is 37 degrees.
        assertThat(OutlineShape.isPlausible(quad(0.1f, 0.5f, 0.7f, 0.3f, 0.9f, 0.5f, 0.7f, 0.7f), 1000, 1000)).isFalse()
    }
}

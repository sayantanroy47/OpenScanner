// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RenderSizeTest {
    private val a4 = 210f / 297f

    @Test
    fun a_page_smaller_than_the_cap_is_drawn_at_its_own_size_never_enlarged() {
        val (w, h) = RenderSize.native(measuredWidth = 1500f, measuredHeight = 2100f, aspect = a4)
        // The height is the better-resolved direction here: 2,100 px tall makes a page 1,485 px wide; its width rules.
        assertThat(w).isEqualTo(1500)
        assertThat(h).isEqualTo(Math.round(1500 / a4))
    }

    @Test
    fun a_foreshortened_side_does_not_make_the_page_smaller() {
        // Seen at a slant from below, the page measures only 1,000 px tall, but its 1,000-px width says it is 1,414 px tall.
        val (w, h) = RenderSize.native(measuredWidth = 1000f, measuredHeight = 1000f, aspect = a4)
        assertThat(w).isEqualTo(1000)
        assertThat(h).isEqualTo(Math.round(1000 / a4))
    }

    @Test
    fun a_large_upright_a4_is_capped_at_300_dpi() {
        val (w, h) = RenderSize.native(measuredWidth = 3000f, measuredHeight = 4243f, aspect = a4)
        assertThat(w).isEqualTo(2480)
        assertThat(h).isIn(3507..3508)
    }

    @Test
    fun a_sideways_a4_gets_the_same_300_dpi_as_an_upright_one() {
        val (w, h) = RenderSize.native(measuredWidth = 4243f, measuredHeight = 3000f, aspect = 1f / a4)
        assertThat(h).isEqualTo(2480)
        assertThat(w).isIn(3507..3508)
    }

    @Test
    fun a_long_receipt_keeps_its_width() {
        val (w, h) = RenderSize.native(measuredWidth = 900f, measuredHeight = 5400f, aspect = 1f / 6f)
        assertThat(w).isEqualTo(900)
        assertThat(h).isEqualTo(5400)
    }

    @Test
    fun a_preview_is_the_same_shape_at_a_share_of_the_size() {
        val (w, h) = RenderSize.native(measuredWidth = 1500f, measuredHeight = 2100f, aspect = a4, scale = 0.4f)
        assertThat(w).isEqualTo(600)
        assertThat(h).isEqualTo(Math.round(1500 / a4 * 0.4f))
    }

    @Test
    fun a_tiny_or_broken_shape_still_gives_a_drawable_size() {
        val (w, h) = RenderSize.native(measuredWidth = 10f, measuredHeight = 10f, aspect = Float.NaN)
        assertThat(w).isEqualTo(RenderSize.MIN_EDGE)
        assertThat(h).isEqualTo(RenderSize.MIN_EDGE)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PageReorderTest {
    /** Two columns of 100 x 140 cells with a 10 gutter: cells 0 1 / 2 3 / 4 5. */
    private val cells = (0 until 6).map { index ->
        val column = index % 2
        val row = index / 2
        val left = column * 110f
        val top = row * 150f
        PageReorder.Cell(index, left, top, left + 100f, top + 140f)
    }

    @Test
    fun the_cell_under_the_point_wins() {
        assertThat(PageReorder.target(cells, x = 160f, y = 220f, from = 0)).isEqualTo(3)
        assertThat(PageReorder.target(cells, x = 20f, y = 20f, from = 5)).isEqualTo(0)
    }

    @Test
    fun a_point_in_a_gutter_goes_to_the_nearest_cell() {
        assertThat(PageReorder.target(cells, x = 105f, y = 70f, from = 4)).isIn(listOf(0, 1))
    }

    @Test
    fun a_point_past_the_last_cell_lands_on_it() {
        assertThat(PageReorder.target(cells, x = 400f, y = 900f, from = 0)).isEqualTo(5)
    }

    @Test
    fun a_point_above_everything_lands_on_the_first_row() {
        assertThat(PageReorder.target(cells, x = 10f, y = -300f, from = 4)).isEqualTo(0)
    }

    @Test
    fun with_no_cells_the_page_stays_where_it_was() {
        assertThat(PageReorder.target(emptyList(), 0f, 0f, from = 3)).isEqualTo(3)
    }

    @Test
    fun a_press_that_barely_moved_is_a_tap_not_a_drag() {
        assertThat(PageReorder.isTap(3f, 4f, slop = 8f)).isTrue()
        assertThat(PageReorder.isTap(30f, 0f, slop = 8f)).isFalse()
    }
}

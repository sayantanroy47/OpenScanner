// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The book modes' "pp. 34-35" counter (M1 1.7-04). */
class BookCounterTest {
    @Test
    fun the_counter_moves_on_two_pages_a_spread() {
        assertThat(BookCounter.nextSpread(startPage = 34, pagesTaken = 0)).isEqualTo(34 to 35)
        assertThat(BookCounter.nextSpread(startPage = 34, pagesTaken = 2)).isEqualTo(36 to 37)
        assertThat(BookCounter.nextSpread(startPage = 1, pagesTaken = 6)).isEqualTo(7 to 8)
    }

    @Test
    fun only_a_page_number_is_taken_as_the_start() {
        assertThat(BookCounter.parse(" 120 ")).isEqualTo(120)
        assertThat(BookCounter.parse("0")).isNull()
        assertThat(BookCounter.parse("xii")).isNull()
        assertThat(BookCounter.parse("")).isNull()
    }
}

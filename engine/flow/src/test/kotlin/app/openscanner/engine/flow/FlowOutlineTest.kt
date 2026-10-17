// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Outline entries are placed on the pages their text starts on (FR-CNV-011), and their levels are kept to what an outline can show.
 * Pure arithmetic over line numbers, so it runs on the host JVM.
 */
class FlowOutlineTest {
    /** Pages of the given line counts, in order: page 0 holds the first count of lines, and so on. */
    private fun pagesOf(vararg lineCounts: Int): List<IntRange> {
        var first = 0
        return lineCounts.map { count ->
            val range = first until first + count
            first += count
            range
        }
    }

    @Test
    fun a_line_is_on_the_page_whose_lines_hold_it() {
        val pages = pagesOf(3, 4, 2)

        assertThat(pageOfLine(pages, 0)).isEqualTo(0)
        assertThat(pageOfLine(pages, 2)).isEqualTo(0)
        assertThat(pageOfLine(pages, 3)).isEqualTo(1)
        assertThat(pageOfLine(pages, 6)).isEqualTo(1)
        assertThat(pageOfLine(pages, 7)).isEqualTo(2)
    }

    @Test
    fun a_line_past_the_last_page_is_on_the_last_page_and_no_pages_is_page_zero() {
        assertThat(pageOfLine(pagesOf(3, 2), 40)).isEqualTo(1)
        assertThat(pageOfLine(emptyList(), 5)).isEqualTo(0)
    }

    @Test
    fun a_page_with_no_lines_is_passed_over() {
        val pages = listOf(0..2, IntRange.EMPTY, 3..4)

        assertThat(pageOfLine(pages, 3)).isEqualTo(2)
    }

    @Test
    fun each_entry_takes_the_page_of_the_line_its_offset_is_on() {
        // Offsets 0, 10, 25 are on lines 0, 1, 4; the pages hold lines 0..2, 3..3 and 4..5.
        val lineOfOffset = mapOf(0 to 0, 10 to 1, 25 to 4)
        val marks = listOf(FlowMark("One", 0, 0), FlowMark("Two", 10, 0), FlowMark("Three", 25, 0))

        val placed = pageMarks(marks, { lineOfOffset.getValue(it) }, pagesOf(3, 1, 2))

        assertThat(placed.map { it.pageIndex }).containsExactly(0, 0, 2).inOrder()
        assertThat(placed.map { it.title }).containsExactly("One", "Two", "Three").inOrder()
    }

    @Test
    fun levels_never_jump_more_than_one_below_the_entry_before_them() {
        val marks = listOf(
            FlowMark("A", 0, 0),
            FlowMark("B", 0, 3),
            FlowMark("C", 0, 1),
            FlowMark("D", 0, 0),
            FlowMark("E", 0, 2),
        )

        val placed = pageMarks(marks, { 0 }, pagesOf(1))

        assertThat(placed.map { it.depth }).containsExactly(0, 1, 1, 0, 1).inOrder()
    }

    @Test
    fun the_first_entry_is_at_the_top_whatever_its_level_was() {
        val placed = pageMarks(listOf(FlowMark("Deep", 0, 4)), { 0 }, pagesOf(1))

        assertThat(placed.single().depth).isEqualTo(0)
    }

    @Test
    fun no_entries_places_nothing() {
        assertThat(pageMarks(emptyList(), { 0 }, pagesOf(1))).isEmpty()
    }

    @Test
    fun two_entries_at_the_same_offset_are_on_the_same_page_and_both_kept() {
        val placed = pageMarks(listOf(FlowMark("Empty", 7, 0), FlowMark("Next", 7, 0)), { 4 }, pagesOf(2, 2, 2))

        assertThat(placed.map { it.pageIndex }).containsExactly(2, 2).inOrder()
        assertThat(placed.map { it.title }).containsExactly("Empty", "Next").inOrder()
    }
}

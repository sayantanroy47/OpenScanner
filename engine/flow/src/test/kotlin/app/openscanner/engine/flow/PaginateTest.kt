// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Lines are cut into pages whole (FR-CNV-011): every line lands on exactly one page, in order, no page is taller than the page, and a
 * line that is taller than a page gets a page to itself. Pure arithmetic over line positions, so it runs on the host JVM.
 */
class PaginateTest {
    /** Lines of the given heights, stacked from the top: the positions the text layout would report. */
    private fun layoutOf(heights: List<Int>): Pair<(Int) -> Int, (Int) -> Int> {
        val tops = IntArray(heights.size)
        val bottoms = IntArray(heights.size)
        var y = 0
        heights.forEachIndexed { index, height ->
            tops[index] = y
            y += height
            bottoms[index] = y
        }
        return Pair({ index: Int -> tops[index] }, { index: Int -> bottoms[index] })
    }

    private fun pagesOf(heights: List<Int>, pageHeight: Int): List<IntRange> {
        val (top, bottom) = layoutOf(heights)
        return paginate(heights.size, top, bottom, pageHeight)
    }

    @Test
    fun whole_lines_fill_each_page_and_the_next_line_starts_the_next_page() {
        // Ten lines of height 10 on pages of height 35: three lines fit a page (30), a fourth would not (40).
        val pages = pagesOf(List(10) { 10 }, pageHeight = 35)

        assertThat(pages).containsExactly(0..2, 3..5, 6..8, 9..9).inOrder()
    }

    @Test
    fun every_line_is_on_exactly_one_page_in_order() {
        val heights = listOf(12, 7, 30, 9, 9, 22, 4, 18, 18, 6, 11)
        val pages = pagesOf(heights, pageHeight = 40)

        val covered = pages.flatMap { it.toList() }
        assertThat(covered).containsExactlyElementsIn(heights.indices).inOrder()
    }

    @Test
    fun no_page_is_taller_than_the_page_unless_one_line_is_taller_on_its_own() {
        val heights = listOf(12, 7, 30, 9, 9, 22, 4, 18, 18, 6, 11)
        val (top, bottom) = layoutOf(heights)
        val pages = paginate(heights.size, top, bottom, 40)

        for (page in pages) {
            val height = bottom(page.last) - top(page.first)
            if (page.count() > 1) assertThat(height).isAtMost(40)
        }
    }

    @Test
    fun a_line_taller_than_a_page_gets_a_page_to_itself() {
        val pages = pagesOf(listOf(10, 90, 10), pageHeight = 50)

        assertThat(pages).containsExactly(0..0, 1..1, 2..2).inOrder()
    }

    @Test
    fun a_text_that_fits_one_page_is_one_page() {
        assertThat(pagesOf(listOf(10, 10, 10), pageHeight = 100)).containsExactly(0..2)
    }

    @Test
    fun an_empty_text_is_one_empty_page() {
        val pages = paginate(0, { 0 }, { 0 }, 100)

        assertThat(pages).hasSize(1)
        assertThat(pages.single().isEmpty()).isTrue()
    }

    @Test
    fun the_last_page_can_be_shorter_than_the_others() {
        val pages = pagesOf(List(7) { 10 }, pageHeight = 30)

        assertThat(pages).containsExactly(0..2, 3..5, 6..6).inOrder()
    }
}

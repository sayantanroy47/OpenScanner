// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A page is read in the order a person reads it, not the order lines were found in (M1 1.8-03). */
class ReadingOrderTest {
    private val h = 0.02f

    private fun line(left: Float, top: Float, width: Float = 0.3f) = ReadingOrder.Box(left, top, left + width, top + h)

    /** A column of [count] lines of text, one line pitch apart, starting at [top]. */
    private fun column(left: Float, top: Float, count: Int, pitch: Float = 0.03f, width: Float = 0.3f) =
        List(count) { line(left, top + it * pitch, width) }

    private fun order(boxes: List<ReadingOrder.Box>) = ReadingOrder.blocks(boxes).flatMap { it.lines }

    @Test
    fun a_single_column_is_read_top_to_bottom_whatever_order_it_was_found_in() {
        val boxes = column(0.1f, 0.1f, 6).shuffled(java.util.Random(7))

        val read = order(boxes)

        assertThat(read.map { boxes[it].top }).isInStrictOrder()
    }

    @Test
    fun two_columns_are_read_left_then_right_even_though_their_lines_pair_up() {
        val left = column(0.08f, 0.1f, 8, width = 0.38f)
        val right = column(0.54f, 0.1f, 8, width = 0.38f)
        val boxes = (left + right).shuffled(java.util.Random(3))

        val read = order(boxes)

        val lefts = read.map { boxes[it].left < 0.5f }
        assertThat(lefts.take(8).all { it }).isTrue()
        assertThat(lefts.drop(8).none { it }).isTrue()
        assertThat(read.take(8).map { boxes[it].top }).isInStrictOrder()
        assertThat(read.drop(8).map { boxes[it].top }).isInStrictOrder()
    }

    @Test
    fun a_title_across_the_page_comes_before_the_columns_under_it() {
        val title = ReadingOrder.Box(0.1f, 0.05f, 0.9f, 0.075f)
        val boxes = listOf(title) + column(0.08f, 0.15f, 5, width = 0.38f) + column(0.54f, 0.15f, 5, width = 0.38f)

        val shuffled = boxes.shuffled(java.util.Random(11))
        val read = order(shuffled)

        assertThat(shuffled[read.first()]).isEqualTo(title)
        assertThat(read).hasSize(boxes.size)
    }

    @Test
    fun paragraphs_are_separate_blocks_and_keep_their_order() {
        val first = column(0.1f, 0.1f, 3)
        val second = column(0.1f, 0.1f + 3 * 0.03f + 0.03f, 3)

        val blocks = ReadingOrder.blocks(first + second)

        assertThat(blocks).hasSize(2)
        assertThat(blocks[0].lines).containsExactly(0, 1, 2).inOrder()
        assertThat(blocks[1].lines).containsExactly(3, 4, 5).inOrder()
    }

    @Test
    fun the_ordinary_gap_between_lines_does_not_split_a_paragraph() {
        assertThat(ReadingOrder.blocks(column(0.1f, 0.1f, 10))).hasSize(1)
    }

    @Test
    fun one_printed_line_found_as_two_boxes_is_read_left_to_right() {
        val boxes = listOf(line(0.55f, 0.1f, 0.3f), line(0.1f, 0.1f, 0.3f), line(0.1f, 0.13f, 0.5f))

        val read = order(boxes)

        assertThat(read).containsExactly(1, 0, 2).inOrder()
    }

    @Test
    fun a_ragged_right_edge_is_not_a_gutter() {
        val widths = listOf(0.5f, 0.42f, 0.55f, 0.3f, 0.47f, 0.52f)
        val boxes = widths.mapIndexed { i, w -> line(0.1f, 0.1f + i * 0.03f, w) }

        assertThat(ReadingOrder.blocks(boxes)).hasSize(1)
    }

    @Test
    fun a_label_and_its_figure_stay_together_the_way_a_receipt_prints_them() {
        // Items on the left, prices a long way right: a wide band, but the prices are narrow next to it.
        val items = List(6) { line(0.1f, 0.1f + it * 0.03f, 0.25f) }
        val prices = List(6) { line(0.7f, 0.1f + it * 0.03f, 0.08f) }
        val boxes = (items + prices).shuffled(java.util.Random(2))

        val read = order(boxes)

        // Row by row: each item is followed by its own price.
        read.chunked(2).forEach { (label, figure) ->
            assertThat(boxes[label].left).isLessThan(boxes[figure].left)
            assertThat(boxes[label].top).isEqualTo(boxes[figure].top)
        }
        assertThat(ReadingOrder.blocks(boxes)).hasSize(1)
    }

    @Test
    fun every_line_appears_exactly_once() {
        val boxes = column(0.08f, 0.1f, 7) + column(0.56f, 0.1f, 7) + column(0.3f, 0.6f, 4)

        val read = order(boxes.shuffled(java.util.Random(5)))

        assertThat(read.sorted()).isEqualTo((0 until boxes.size).toList())
    }

    @Test
    fun an_empty_page_and_a_single_line_are_handled() {
        assertThat(ReadingOrder.blocks(emptyList())).isEmpty()
        assertThat(ReadingOrder.blocks(listOf(line(0.1f, 0.1f)))).containsExactly(ReadingOrder.Block(listOf(0)))
    }

    @Test
    fun a_gutter_about_one_line_height_wide_splits_two_justified_columns() {
        // Justified columns reach their edges, so the band between them is the gutter itself: 0.9 of a line height.
        val gutter = 0.9f * h
        val left = column(0.06f, 0.1f, 8, width = 0.4f)
        val right = column(0.06f + 0.4f + gutter, 0.1f, 8, width = 0.4f)
        val boxes = (left + right).shuffled(java.util.Random(9))

        val blocks = ReadingOrder.blocks(boxes)

        assertThat(blocks).hasSize(2)
        // The right column starts at 0.478, so the sides are told apart by a line between the two columns' left edges.
        assertThat(blocks.map { b -> b.lines.map { boxes[it].left < 0.3f }.distinct() })
            .containsExactly(listOf(true), listOf(false)).inOrder()
    }

    @Test
    fun a_gutter_under_point_eight_of_a_line_height_is_not_a_split_on_its_own() {
        val gutter = 0.5f * h
        val left = column(0.06f, 0.1f, 8, width = 0.4f)
        val right = column(0.06f + 0.4f + gutter, 0.1f, 8, width = 0.4f)

        assertThat(ReadingOrder.blocks(left + right)).hasSize(1)
    }

    @Test
    fun the_gutter_threshold_can_be_set_by_a_caller_whose_boxes_are_not_one_unit() {
        // A 1.2-line-height band is split at the new default and kept whole at 1.5, which is how the layout's fraction
        // boxes keep the threshold they were tuned with.
        val gutter = 1.2f * h
        val left = column(0.06f, 0.1f, 8, width = 0.4f)
        val right = column(0.06f + 0.4f + gutter, 0.1f, 8, width = 0.4f)
        val boxes = left + right

        assertThat(ReadingOrder.blocks(boxes)).hasSize(2)
        assertThat(ReadingOrder.blocks(boxes, minVerticalGap = 1.5f)).hasSize(1)
    }
}

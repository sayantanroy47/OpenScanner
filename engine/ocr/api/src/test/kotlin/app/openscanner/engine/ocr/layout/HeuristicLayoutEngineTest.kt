// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.ocr.layout

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

/**
 * The layout analyser, checked on synthetic pages whose reading order is known by construction (M3 5.2, FR-OCR-011).
 *
 * The reading-order exit criterion is measured on [corpus]: each page is laid out in columns with paragraph gaps, a
 * full-width heading or none, and the page passes when every line comes out in the order a reader follows. The corpus is
 * generated, not scanned, so the expected order is exact rather than judged.
 */
class HeuristicLayoutEngineTest {
    private val h = 0.015f

    private fun line(text: String, left: Float, top: Float, right: Float, height: Float = h) =
        LayoutLine(text = text, left = left, top = top, right = right, bottom = top + height)

    private fun analyse(vararg lines: LayoutLine): PageLayout =
        HeuristicLayoutEngine.analyze(listOf(LayoutPage(lines.toList()))).pages.single()

    /** One synthetic page: its lines and the texts in the order a reader follows them. */
    private class Page(val lines: List<LayoutLine>, val expected: List<String>)

    /**
     * A page of [columns] text columns, [counts] lines each, with a paragraph gap after the lines listed in [breaks] (one
     * set per column), and an optional full-width heading above the columns. Line texts are unique, so the order is exact.
     */
    private fun columnPage(
        columns: Int,
        counts: List<Int>,
        breaks: List<Set<Int>>,
        heading: Boolean,
    ): Page {
        val margin = 0.08f
        val usable = 0.84f
        val gutter = 0.04f
        val width = (usable - gutter * (columns - 1)) / columns
        val lines = ArrayList<LayoutLine>()
        val expected = ArrayList<String>()
        var top = 0.12f
        if (heading) {
            lines += line("Chapter heading", margin, top, margin + usable, height = 1.6f * h)
            expected += "Chapter heading"
            top += 1.6f * h + 1.0f * h
        }
        for (column in 0 until columns) {
            val left = margin + column * (width + gutter)
            var y = top
            for (k in 0 until counts[column]) {
                val text = "c$column-l$k"
                lines += line(text, left, y, left + width)
                expected += text
                y += h + if (k in breaks[column]) 1.5f * h else 0.5f * h
            }
        }
        // The expected order is column by column, but the lines were appended column by column too, so the lines list is
        // already in reading order; the test shuffles it before analysis so the analyser has to find the order.
        return Page(lines, expected)
    }

    private fun corpus(): List<Page> = listOf(
        columnPage(2, listOf(9, 7), listOf(setOf(3), setOf(4)), heading = false),
        columnPage(2, listOf(8, 8), listOf(setOf(2, 5), setOf(3)), heading = false),
        columnPage(2, listOf(10, 6), listOf(setOf(4), setOf(1)), heading = true),
        columnPage(2, listOf(7, 9), listOf(setOf(3, 6), setOf(5)), heading = true),
        columnPage(2, listOf(6, 6), listOf(setOf(2), setOf(4)), heading = false),
        columnPage(3, listOf(9, 7, 8), listOf(setOf(3), setOf(4), setOf(5)), heading = false),
        columnPage(3, listOf(8, 8, 7), listOf(setOf(2), setOf(5), setOf(3)), heading = true),
        columnPage(3, listOf(6, 9, 6), listOf(setOf(4), setOf(2), setOf(4)), heading = false),
        columnPage(2, listOf(11, 8), listOf(setOf(5), setOf(2, 6)), heading = true),
        columnPage(3, listOf(7, 7, 7), listOf(setOf(1), setOf(3), setOf(6)), heading = false),
    )

    @Test
    fun a_multi_column_corpus_is_read_in_reading_order_on_at_least_ninety_percent_of_pages() {
        val pages = corpus()
        val rng = Random(20261017)
        val passed = pages.count { page ->
            val shuffled = page.lines.shuffled(rng)
            val read = HeuristicLayoutEngine.analyze(listOf(LayoutPage(shuffled))).pages.single().lines.map { it.text }
            read == page.expected
        }

        assertThat(passed.toFloat() / pages.size).isAtLeast(0.9f)
    }

    @Test
    fun a_full_width_heading_is_read_before_the_columns_under_it() {
        val page = columnPage(2, listOf(4, 4), listOf(emptySet(), emptySet()), heading = true)

        val read = HeuristicLayoutEngine.analyze(listOf(LayoutPage(page.lines.reversed()))).pages.single().lines.map { it.text }

        assertThat(read.first()).isEqualTo("Chapter heading")
    }

    @Test
    fun two_columns_report_two_columns_and_their_blocks_say_which_one() {
        val page = columnPage(2, listOf(6, 6), listOf(setOf(2), setOf(2)), heading = false)

        val layout = HeuristicLayoutEngine.analyze(listOf(LayoutPage(page.lines))).pages.single()

        assertThat(layout.columns).isEqualTo(2)
        val leftColumn = layout.blocks.filter { it.column == 0 }.flatMap { it.lines }.map { it.text }
        assertThat(leftColumn).containsExactly("c0-l0", "c0-l1", "c0-l2", "c0-l3", "c0-l4", "c0-l5").inOrder()
    }

    @Test
    fun a_single_column_page_has_one_column_and_reads_top_to_bottom() {
        val lines = List(7) { k -> line("row$k", 0.1f, 0.12f + k * 1.5f * h, 0.9f) }

        val layout = analyse(*lines.shuffled(Random(3)).toTypedArray())

        assertThat(layout.columns).isEqualTo(1)
        assertThat(layout.lines.map { it.text }).containsExactly(*lines.map { it.text }.toTypedArray()).inOrder()
    }

    @Test
    fun a_line_set_much_larger_than_the_body_is_a_level_one_heading() {
        val title = line("Introduction", 0.1f, 0.12f, 0.5f, height = 2.0f * h)
        val body = List(4) { k -> line("body $k", 0.1f, 0.2f + k * 1.5f * h, 0.9f) }

        val layout = analyse(title, *body.toTypedArray())

        val heading = layout.headings.single()
        assertThat(heading.text).isEqualTo("Introduction")
        assertThat(heading.level).isEqualTo(1)
    }

    @Test
    fun a_moderately_larger_line_is_a_lower_heading_level() {
        val title = line("Method", 0.1f, 0.12f, 0.3f, height = 1.5f * h)
        val body = List(4) { k -> line("body $k", 0.1f, 0.2f + k * 1.5f * h, 0.9f) }

        val heading = analyse(title, *body.toTypedArray()).headings.single()

        assertThat(heading.level).isEqualTo(2)
    }

    @Test
    fun a_large_sentence_ending_in_a_full_stop_is_not_a_heading() {
        val sentence = line("This is a large sentence that ends the paragraph.", 0.1f, 0.12f, 0.9f, height = 1.6f * h)
        val body = List(3) { k -> line("body $k", 0.1f, 0.2f + k * 1.5f * h, 0.9f) }

        assertThat(analyse(sentence, *body.toTypedArray()).headings).isEmpty()
    }

    @Test
    fun a_bullet_starts_a_list_item_and_its_continuation_stays_with_it() {
        val lines = listOf(
            line("• first point", 0.1f, 0.2f, 0.6f),
            line("second line of the first point", 0.13f, 0.2f + 1.5f * h, 0.7f),
            line("• second point", 0.1f, 0.2f + 3f * h, 0.6f),
        )

        val items = analyse(*lines.toTypedArray()).blocks.filter { it.kind == BlockKind.LIST_ITEM }

        assertThat(items).hasSize(2)
        assertThat(items.first().lines.map { it.text }).containsExactly("• first point", "second line of the first point").inOrder()
    }

    @Test
    fun a_numbered_marker_starts_a_list_item() {
        val lines = listOf(line("1. Open the lid", 0.1f, 0.2f, 0.6f), line("2) Close it", 0.1f, 0.2f + 1.5f * h, 0.6f))

        val kinds = analyse(*lines.toTypedArray()).blocks.map { it.kind }

        assertThat(kinds).containsExactly(BlockKind.LIST_ITEM, BlockKind.LIST_ITEM).inOrder()
    }

    @Test
    fun an_indented_list_item_is_one_level_deeper() {
        val lines = listOf(
            line("- outer", 0.1f, 0.2f, 0.6f),
            line("- inner", 0.25f, 0.2f + 1.5f * h, 0.7f),
        )

        val levels = analyse(*lines.toTypedArray()).blocks.map { it.level }

        assertThat(levels).containsExactly(0, 1).inOrder()
    }

    @Test
    fun cells_that_line_up_over_three_rows_are_a_table_with_those_cells() {
        val rows = listOf(
            listOf("Item", "Qty", "Price"),
            listOf("Coffee", "2", "4.00"),
            listOf("Bagel", "1", "2.50"),
        )
        val lines = rows.mapIndexed { k, cells ->
            val top = 0.2f + k * 1.5f * h
            val lefts = listOf(0.1f, 0.5f, 0.7f)
            val widths = listOf(0.15f, 0.05f, 0.08f)
            val segments = cells.indices.map { c -> LayoutSegment(lefts[c], lefts[c] + widths[c], cells[c]) }
            LayoutLine(
                text = cells.joinToString(" "),
                left = 0.1f,
                top = top,
                right = 0.78f,
                bottom = top + h,
                segments = segments,
            )
        }

        val tables = analyse(*lines.toTypedArray()).blocks.filter { it.kind == BlockKind.TABLE }

        assertThat(tables).hasSize(1)
        assertThat(tables.single().rows).isEqualTo(rows)
    }

    @Test
    fun two_rows_are_not_a_table() {
        val lines = listOf(
            LayoutLine("a b", 0.1f, 0.2f, 0.4f, 0.2f + h, listOf(LayoutSegment(0.1f, 0.15f, "a"), LayoutSegment(0.3f, 0.35f, "b"))),
            LayoutLine(
                "c d",
                0.1f,
                0.2f + 1.5f * h,
                0.4f,
                0.2f + 2.5f * h,
                listOf(LayoutSegment(0.1f, 0.15f, "c"), LayoutSegment(0.3f, 0.35f, "d")),
            ),
        )

        assertThat(analyse(*lines.toTypedArray()).blocks.any { it.kind == BlockKind.TABLE }).isFalse()
    }

    @Test
    fun a_gap_taller_than_a_paragraph_break_starts_a_new_paragraph() {
        val first = List(2) { k -> line("p1 $k", 0.1f, 0.2f + k * 1.5f * h, 0.9f) }
        val second = List(2) { k -> line("p2 $k", 0.1f, 0.2f + 4f * h + k * 1.5f * h, 0.9f) }

        val paragraphs = analyse(*(first + second).toTypedArray()).blocks.filter { it.kind == BlockKind.PARAGRAPH }

        assertThat(paragraphs.map { it.text }).containsExactly("p1 0 p1 1", "p2 0 p2 1").inOrder()
    }

    @Test
    fun a_running_header_repeated_across_pages_and_a_changing_page_number_are_headers_and_footers() {
        val pages = (1..4).map { number ->
            LayoutPage(
                listOf(
                    line("Journal of Things", 0.3f, 0.02f, 0.7f),
                    line("Body text of page $number", 0.1f, 0.2f, 0.9f),
                    line("Page $number of 4", 0.45f, 0.95f, 0.55f),
                ),
            )
        }

        val layout = HeuristicLayoutEngine.analyze(pages)

        layout.pages.forEach { page ->
            assertThat(page.blocks.filter { it.kind == BlockKind.HEADER }.map { it.text }).containsExactly("Journal of Things")
            assertThat(page.blocks.filter { it.kind == BlockKind.FOOTER }).hasSize(1)
            assertThat(page.bodyText).doesNotContain("Journal")
        }
    }

    @Test
    fun a_lone_bare_page_number_in_the_margin_is_a_footer_even_on_one_page() {
        val layout = analyse(
            line("Some body text", 0.1f, 0.2f, 0.9f),
            line("7", 0.5f, 0.95f, 0.52f),
        )

        assertThat(layout.blocks.last().kind).isEqualTo(BlockKind.FOOTER)
        assertThat(layout.bodyText).isEqualTo("Some body text")
    }

    @Test
    fun a_line_in_the_middle_of_a_single_page_is_never_a_running_header() {
        val layout = analyse(line("Only once", 0.1f, 0.2f, 0.9f))

        assertThat(layout.blocks.map { it.kind }).containsExactly(BlockKind.PARAGRAPH)
    }

    @Test
    fun an_empty_page_has_no_blocks_and_one_column() {
        val layout = HeuristicLayoutEngine.analyze(listOf(LayoutPage(emptyList()))).pages.single()

        assertThat(layout.blocks).isEmpty()
        assertThat(layout.columns).isEqualTo(1)
    }

    @Test
    fun the_headings_of_a_document_come_with_their_page_numbers() {
        val first =
            LayoutPage(
                listOf(line("Part A", 0.1f, 0.2f, 0.4f, height = 2f * h)) +
                    List(3) { k -> line("a$k", 0.1f, 0.3f + k * 1.5f * h, 0.9f) },
            )
        val second =
            LayoutPage(
                listOf(line("Part B", 0.1f, 0.2f, 0.4f, height = 2f * h)) +
                    List(3) { k -> line("b$k", 0.1f, 0.3f + k * 1.5f * h, 0.9f) },
            )

        val headings = HeuristicLayoutEngine.analyze(listOf(first, second)).headings()

        assertThat(headings.map { it.first to it.second.text }).containsExactly(0 to "Part A", 1 to "Part B").inOrder()
    }

    @Test
    fun a_page_of_ocr_words_becomes_layout_lines_split_into_segments_at_wide_gaps() {
        val word = { text: String, x0: Float, x1: Float, y: Float ->
            app.openscanner.engine.ocr.OcrWord(
                text = text,
                corners = listOf(
                    app.openscanner.core.model.Point(x0, y),
                    app.openscanner.core.model.Point(x1, y),
                    app.openscanner.core.model.Point(x1, y + 0.02f),
                    app.openscanner.core.model.Point(x0, y + 0.02f),
                ),
                confidence = 0.9f,
            )
        }
        val result = app.openscanner.engine.ocr.OcrPageResult(
            pageId = "p",
            lines = listOf(
                app.openscanner.engine.ocr.OcrLine(
                    listOf(word("Coffee", 0.1f, 0.2f, 0.3f), word("shop", 0.21f, 0.27f, 0.3f), word("4.00", 0.6f, 0.65f, 0.3f)),
                ),
            ),
            languageTag = "en",
            engine = "test",
            engineVersion = "1",
        )

        val lines = result.toLayoutPage().lines

        assertThat(lines).hasSize(1)
        assertThat(lines.single().text).isEqualTo("Coffee shop 4.00")
        assertThat(lines.single().segments.map { it.text }).containsExactly("Coffee shop", "4.00").inOrder()
    }

    @Test
    fun a_bold_line_that_is_not_large_is_a_heading_when_the_body_is_regular() {
        val title = LayoutLine("Setup", 0.1f, 0.12f, 0.3f, 0.12f + h, bold = true)
        val body = List(4) { k -> line("body $k", 0.1f, 0.2f + k * 1.5f * h, 0.9f) }

        val heading = analyse(title, *body.toTypedArray()).headings.single()

        assertThat(heading.text).isEqualTo("Setup")
        assertThat(heading.level).isEqualTo(3)
    }

    @Test
    fun bold_text_throughout_is_the_body_and_has_no_headings() {
        val lines = List(4) { k -> LayoutLine("bold body $k", 0.1f, 0.2f + k * 1.5f * h, 0.9f, 0.2f + k * 1.5f * h + h, bold = true) }

        assertThat(analyse(*lines.toTypedArray()).headings).isEmpty()
    }

    @Test
    fun a_picture_takes_the_text_on_it_and_sits_in_reading_order_by_its_top_edge() {
        val before = line("before the picture", 0.1f, 0.1f, 0.9f)
        val label = line("diagram label", 0.3f, 0.25f, 0.5f)
        val after = line("after the picture", 0.1f, 0.5f, 0.9f)
        val picture = LayoutBox(left = 0.1f, top = 0.2f, right = 0.9f, bottom = 0.4f)

        val layout = HeuristicLayoutEngine.analyze(listOf(LayoutPage(listOf(before, label, after), figures = listOf(picture))))
            .pages.single()

        assertThat(layout.blocks.map { it.kind }).containsExactly(BlockKind.PARAGRAPH, BlockKind.FIGURE, BlockKind.PARAGRAPH).inOrder()
        val figure = layout.blocks[1]
        assertThat(figure.box).isEqualTo(picture)
        assertThat(figure.lines.map { it.text }).containsExactly("diagram label")
        assertThat(layout.bodyText).doesNotContain("diagram label")
        assertThat(layout.bodyText).contains("after the picture")
    }

    @Test
    fun a_picture_with_no_text_on_it_is_still_a_figure_block() {
        val picture = LayoutBox(left = 0.1f, top = 0.2f, right = 0.9f, bottom = 0.4f)

        val figure = HeuristicLayoutEngine.analyze(listOf(LayoutPage(listOf(line("body", 0.1f, 0.6f, 0.9f)), listOf(picture))))
            .pages.single().blocks.single { it.kind == BlockKind.FIGURE }

        assertThat(figure.lines).isEmpty()
        assertThat(figure.box).isEqualTo(picture)
    }
}

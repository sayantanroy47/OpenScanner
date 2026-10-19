// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.PageLayout
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Base64

/** The HTML writer (M5 5.3, FR-CNV-009): headings, paragraphs, nested lists, tables, figures and columns. */
class HtmlWriterTest {
    private val document = Fixtures.document()
    private val html = HtmlWriter.write(document)

    private fun one(text: String, kind: BlockKind = BlockKind.PARAGRAPH): OfficeDocument = OfficeDocument(
        title = "Notes",
        pages = listOf(
            OfficePage(
                index = 0,
                widthPt = Fixtures.PAGE_WIDTH,
                heightPt = Fixtures.PAGE_HEIGHT,
                layout = PageLayout(0, listOf(Fixtures.block(kind, Fixtures.line(text, 0.1f, 0.1f, 0.6f, 0.12f))), 1),
            ),
        ),
        created = Fixtures.CREATED,
    )

    // ---- The page ---------------------------------------------------------------------------------------------------

    @Test
    fun the_page_is_an_html5_document_with_its_language_and_title() {
        assertThat(html).startsWith("<!DOCTYPE html>")
        assertThat(html).contains("<html lang=\"en\">")
        assertThat(html).contains("<meta charset=\"utf-8\">")
        assertThat(html).contains("<title>${Fixtures.TITLE}</title>")
    }

    @Test
    fun an_undetermined_language_is_not_written_as_a_lang_attribute() {
        val undetermined = HtmlWriter.write(one("Text"))
        assertThat(undetermined).contains("<html>\n")
        assertThat(undetermined).doesNotContain("lang=")
    }

    @Test
    fun the_title_and_the_text_are_escaped() {
        val doc = OfficeDocument("Tom & <Jerry>", one("a < b & c").pages, Fixtures.CREATED)
        val out = HtmlWriter.write(doc)
        assertThat(out).contains("<title>Tom &amp; &lt;Jerry&gt;</title>")
        assertThat(out).contains("<p>a &lt; b &amp; c</p>")
    }

    @Test
    fun each_page_is_a_section_numbered_from_one() {
        assertThat(html).contains("<section class=\"page\" data-page=\"1\"")
        assertThat(html).contains("<section class=\"page\" data-page=\"2\">")
        assertThat(Regex("<section ").findAll(html).count()).isEqualTo(2)
    }

    @Test
    fun a_two_column_page_is_laid_out_in_two_columns_and_a_one_column_page_is_not() {
        assertThat(html).contains("data-page=\"1\" style=\"column-count: 2\"")
        assertThat(html).contains("<section class=\"page\" data-page=\"2\">")
    }

    @Test
    fun headers_and_footers_are_not_written() {
        assertThat(html).doesNotContain("Company report")
        assertThat(html).doesNotContain("Page 1")
    }

    // ---- Text ------------------------------------------------------------------------------------------------------

    @Test
    fun headings_are_h1_to_h3_at_their_levels() {
        assertThat(html).contains("<h1>${Fixtures.TITLE}</h1>")
        assertThat(html).contains("<h2>Findings</h2>")
        assertThat(html).contains("<h1>Appendix</h1>")
    }

    @Test
    fun a_bold_line_is_strong_and_the_text_around_it_is_not() {
        assertThat(html).contains("<p><strong>Lead in.</strong> Regular body text follows.</p>")
    }

    @Test
    fun a_paragraph_that_is_only_spaces_has_no_strong_element() {
        val out = HtmlWriter.write(one("   "))
        assertThat(out).doesNotContain("<strong>")
    }

    @Test
    fun a_heading_level_outside_one_to_three_is_brought_into_range() {
        val doc = OfficeDocument(
            "Levels",
            listOf(
                OfficePage(
                    index = 0,
                    widthPt = 595f,
                    heightPt = 842f,
                    layout = PageLayout(
                        0,
                        listOf(
                            Fixtures.block(BlockKind.HEADING, Fixtures.line("Deep", 0.1f, 0.1f, 0.4f, 0.12f), level = 9),
                            Fixtures.block(BlockKind.HEADING, Fixtures.line("Top", 0.1f, 0.2f, 0.4f, 0.22f), level = 0),
                        ),
                        1,
                    ),
                ),
            ),
            Fixtures.CREATED,
        )
        val out = HtmlWriter.write(doc)
        assertThat(out).contains("<h3>Deep</h3>")
        assertThat(out).contains("<h1>Top</h1>")
    }

    // ---- Lists -----------------------------------------------------------------------------------------------------

    @Test
    fun a_bullet_list_with_a_numbered_list_nested_under_it() {
        assertThat(html).contains(
            "<ul><li>first item</li><li>second item<ol><li>step one</li><li>step two</li></ol></li></ul>",
        )
    }

    @Test
    fun a_list_item_that_is_shallower_than_the_first_closes_its_deeper_list_first() {
        val out = StringBuilder()
        HtmlWriter.renderList(
            listOf(
                Fixtures.block(BlockKind.LIST_ITEM, Fixtures.line("• deep", 0.1f, 0.1f, 0.4f, 0.12f), level = 2),
                Fixtures.block(BlockKind.LIST_ITEM, Fixtures.line("• shallow", 0.1f, 0.2f, 0.4f, 0.22f), level = 0),
            ),
            out,
        )
        assertThat(out.toString()).isEqualTo("<ul><li>deep</li></ul><ul><li>shallow</li></ul>\n")
    }

    @Test
    fun a_bullet_and_a_number_at_the_same_depth_start_separate_lists() {
        val out = StringBuilder()
        HtmlWriter.renderList(
            listOf(
                Fixtures.block(BlockKind.LIST_ITEM, Fixtures.line("1. a", 0.1f, 0.1f, 0.4f, 0.12f)),
                Fixtures.block(BlockKind.LIST_ITEM, Fixtures.line("• b", 0.1f, 0.2f, 0.4f, 0.22f)),
            ),
            out,
        )
        assertThat(out.toString()).isEqualTo("<ol><li>a</li></ol><ul><li>b</li></ul>\n")
    }

    @Test
    fun a_list_returns_to_its_outer_level_and_stays_one_list() {
        val out = StringBuilder()
        HtmlWriter.renderList(
            listOf(
                Fixtures.block(BlockKind.LIST_ITEM, Fixtures.line("• a", 0.1f, 0.1f, 0.4f, 0.12f), level = 0),
                Fixtures.block(BlockKind.LIST_ITEM, Fixtures.line("• b", 0.1f, 0.2f, 0.4f, 0.22f), level = 1),
                Fixtures.block(BlockKind.LIST_ITEM, Fixtures.line("• c", 0.1f, 0.3f, 0.4f, 0.32f), level = 0),
            ),
            out,
        )
        assertThat(out.toString()).isEqualTo("<ul><li>a<ul><li>b</li></ul></li><li>c</li></ul>\n")
    }

    @Test
    fun a_list_item_marker_is_not_written_twice() {
        assertThat(html).doesNotContain("• first item")
        assertThat(html).doesNotContain("1. step one")
    }

    // ---- Tables ----------------------------------------------------------------------------------------------------

    @Test
    fun a_table_is_a_table_with_a_cell_for_every_column_of_every_row() {
        assertThat(html).contains("<td>Item</td><td>Qty</td><td>Price</td>")
        assertThat(html).contains("<td>Widget</td><td>3</td><td>9.00</td>")
    }

    @Test
    fun a_short_row_is_padded_with_empty_cells() {
        assertThat(html).contains("<tr><td>Gadget</td><td>1</td><td></td></tr>")
    }

    @Test
    fun an_empty_table_writes_nothing() {
        val out = StringBuilder()
        HtmlWriter.renderTable(emptyList(), out)
        assertThat(out.toString()).isEmpty()
    }

    @Test
    fun a_table_row_longer_than_the_first_row_still_gets_its_cell() {
        val out = StringBuilder()
        HtmlWriter.renderTable(listOf(listOf("a"), listOf("b", "c")), out)
        assertThat(out.toString()).contains("<tr><td>a</td><td></td></tr>")
        assertThat(out.toString()).contains("<tr><td>b</td><td>c</td></tr>")
    }

    // ---- Figures ---------------------------------------------------------------------------------------------------

    @Test
    fun a_figure_is_embedded_as_a_data_uri_by_default_and_carries_its_text_as_alt() {
        val prefix = "data:image/png;base64,"
        val start = html.indexOf(prefix)
        assertThat(start).isAtLeast(0)
        val end = html.indexOf('"', start)
        val decoded = Base64.getDecoder().decode(html.substring(start + prefix.length, end))
        assertThat(decoded.contentEquals(document.pages[0].pictures.values.single().png)).isTrue()
        assertThat(html).contains("alt=\"Chart label\"")
    }

    @Test
    fun a_figure_linked_as_a_side_file_names_the_file_it_points_to() {
        val linked = HtmlWriter.write(document, PictureLink.SIDE_FILES)
        assertThat(linked).contains("<img src=\"figure-p1-12.png\" alt=\"Chart label\">")
        assertThat(linked).doesNotContain("data:image")
    }

    @Test
    fun the_side_files_are_the_pictures_the_page_names_with_their_png_bytes() {
        val files = HtmlWriter.sideFiles(document)
        assertThat(files).hasSize(1)
        assertThat(files.single().name).isEqualTo("figure-p1-12.png")
        assertThat(files.single().mimeType).isEqualTo("image/png")
        assertThat(files.single().bytes.contentEquals(document.pages[0].pictures.values.single().png)).isTrue()
    }

    @Test
    fun a_figure_with_no_picture_keeps_its_words_as_a_paragraph() {
        val out = HtmlWriter.write(one("Caption only", kind = BlockKind.FIGURE))
        assertThat(out).contains("<p>Caption only</p>")
        assertThat(out).doesNotContain("<img")
    }
}

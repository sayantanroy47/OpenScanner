// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import app.openscanner.engine.ocr.layout.PageLayout
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The Markdown writer (M5 5.3, FR-CNV-009): frontmatter for Obsidian, the body's structure, and the pictures it links. */
class MarkdownWriterTest {
    private val document = Fixtures.document()
    private val note = MarkdownWriter.write(document)

    private fun single(vararg blocks: app.openscanner.engine.ocr.layout.LayoutBlock, title: String = "Notes"): OfficeDocument =
        OfficeDocument(
            title = title,
            pages = listOf(
                OfficePage(0, Fixtures.PAGE_WIDTH, Fixtures.PAGE_HEIGHT, PageLayout(0, blocks.toList(), 1)),
            ),
            created = Fixtures.CREATED,
        )

    // ---- Frontmatter -----------------------------------------------------------------------------------------------

    @Test
    fun the_note_opens_with_frontmatter_that_obsidian_reads_as_properties() {
        val expected = "---\n" +
            "title: \"Quarterly review\"\n" +
            "date: 2026-10-17\n" +
            "source: \"Test scan\"\n" +
            "language: \"en\"\n" +
            "tags:\n" +
            "  - \"finance\"\n" +
            "  - \"q4\"\n" +
            "---\n\n"
        assertThat(note).startsWith(expected)
    }

    @Test
    fun a_note_with_no_tags_says_so_with_an_empty_list() {
        val untagged = MarkdownWriter.write(OfficeDocument("Plain", document.pages, Fixtures.CREATED))
        assertThat(untagged).contains("\ntags: []\n")
    }

    @Test
    fun an_undetermined_language_is_left_out_of_the_frontmatter() {
        val unknown = MarkdownWriter.write(OfficeDocument("Plain", document.pages, Fixtures.CREATED))
        assertThat(unknown).doesNotContain("language:")
    }

    @Test
    fun the_date_is_the_day_the_document_was_made() {
        assertThat(note).contains("\ndate: 2026-10-17\n")
    }

    @Test
    fun a_quote_or_a_backslash_in_a_frontmatter_value_is_escaped() {
        assertThat(MarkdownWriter.yamlString("a \"b\"\\c")).isEqualTo("\"a \\\"b\\\"\\\\c\"")
    }

    @Test
    fun a_line_break_in_a_frontmatter_value_becomes_a_space() {
        assertThat(MarkdownWriter.yamlString("one\ntwo\r\nthree")).isEqualTo("\"one two three\"")
    }

    @Test
    fun the_title_in_the_frontmatter_is_quoted_so_a_colon_in_it_is_safe() {
        val colon = MarkdownWriter.write(single(title = "Invoice: 2026"))
        assertThat(colon).contains("title: \"Invoice: 2026\"")
    }

    // ---- Body ------------------------------------------------------------------------------------------------------

    @Test
    fun each_page_starts_with_a_comment_so_the_page_breaks_are_kept_without_showing() {
        assertThat(note).contains("<!-- page 1 -->")
        assertThat(note).contains("<!-- page 2 -->")
    }

    @Test
    fun headings_are_atx_headings_at_their_levels() {
        assertThat(note).contains("# Quarterly review\n\n")
        assertThat(note).contains("## Findings\n\n")
        assertThat(note).contains("# Appendix\n\n")
    }

    @Test
    fun a_bold_line_is_bold_emphasis_and_the_regular_text_after_it_is_not() {
        assertThat(note).contains("**Lead in.** Regular body text follows.\n\n")
    }

    @Test
    fun lists_are_bullets_and_numbers_nested_by_level() {
        assertThat(note).contains("- first item\n- second item\n    1. step one\n    1. step two\n")
    }

    @Test
    fun a_list_ends_with_a_blank_line_before_the_next_block() {
        assertThat(note).contains("    1. step two\n\n")
    }

    @Test
    fun a_nested_item_is_indented_past_the_text_of_an_ordered_parent() {
        // "1. " puts the parent's text three columns in, so a nested item needs more than two spaces to be read inside it.
        val nested = MarkdownWriter.write(
            single(
                Fixtures.block(BlockKind.LIST_ITEM, Fixtures.line("1. Parent", 0.1f, 0.1f, 0.6f, 0.12f), level = 0),
                Fixtures.block(BlockKind.LIST_ITEM, Fixtures.line("• Child", 0.1f, 0.2f, 0.6f, 0.22f), level = 1),
            ),
        )
        assertThat(nested).contains("1. Parent\n    - Child\n")
    }

    @Test
    fun a_paragraph_that_starts_like_a_numbered_item_keeps_its_number_as_text() {
        val note = MarkdownWriter.write(
            single(Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("2019. A year of change", 0.1f, 0.1f, 0.6f, 0.12f))),
        )
        // The page's last block is trimmed of its trailing blank line, so the paragraph ends with one line break.
        assertThat(note).contains("<!-- page 1 -->\n\n2019\\. A year of change\n")
        assertThat(note).doesNotContain("\n2019. A year")
    }

    @Test
    fun control_characters_in_the_title_become_spaces_in_the_frontmatter() {
        val titled = single(
            Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("Body", 0.1f, 0.1f, 0.6f, 0.12f)),
            title = "Line one\nLine\ttwo\u0007",
        )
        assertThat(MarkdownWriter.write(titled)).contains("title: \"Line one Line two \"\n")
    }

    @Test
    fun a_table_is_a_pipe_table_with_a_separator_row_and_padded_cells() {
        assertThat(note).contains(
            "| Item | Qty | Price |\n| --- | --- | --- |\n| Widget | 3 | 9.00 |\n| Gadget | 1 |  |\n",
        )
    }

    @Test
    fun a_pipe_inside_a_table_cell_is_escaped() {
        val doc = single(
            Fixtures.block(
                BlockKind.TABLE,
                Fixtures.line(
                    "a|b c",
                    0.1f,
                    0.1f,
                    0.5f,
                    0.12f,
                    segments = listOf(
                        app.openscanner.engine.ocr.layout.LayoutSegment(0.1f, 0.2f, "a|b"),
                        app.openscanner.engine.ocr.layout.LayoutSegment(0.3f, 0.4f, "c"),
                    ),
                ),
            ),
        )
        assertThat(MarkdownWriter.write(doc)).contains("| a\\|b | c |")
    }

    @Test
    fun markdown_punctuation_in_running_text_is_escaped() {
        val doc = single(Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("*star* _under_ [link]", 0.1f, 0.1f, 0.6f, 0.12f)))
        assertThat(MarkdownWriter.write(doc)).contains("\\*star\\* \\_under\\_ \\[link\\]")
    }

    @Test
    fun a_paragraph_that_starts_like_a_heading_or_a_quote_is_escaped_so_it_stays_text() {
        val doc = single(Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("# not a heading", 0.1f, 0.1f, 0.6f, 0.12f)))
        assertThat(MarkdownWriter.write(doc)).contains("\\# not a heading")
    }

    @Test
    fun a_figure_is_an_image_link_to_the_picture_written_beside_the_note() {
        assertThat(note).contains("![Chart label](Quarterly-review-figure-p1-12.png)")
    }

    @Test
    fun a_figure_with_no_picture_keeps_its_words_as_a_paragraph() {
        val doc = single(Fixtures.block(BlockKind.FIGURE, Fixtures.line("Caption", 0.1f, 0.1f, 0.6f, 0.12f)))
        val out = MarkdownWriter.write(doc)
        assertThat(out).contains("Caption\n")
        assertThat(out).doesNotContain("![")
    }

    @Test
    fun headers_and_footers_are_not_written() {
        assertThat(note).doesNotContain("Company report")
        assertThat(note).doesNotContain("Page 1")
    }

    @Test
    fun the_note_ends_with_one_newline() {
        assertThat(note).endsWith("\n")
        assertThat(note.endsWith("\n\n")).isFalse()
    }

    // ---- Pictures --------------------------------------------------------------------------------------------------

    @Test
    fun the_picture_files_are_named_with_the_slug_the_note_links_them_by() {
        val files = MarkdownWriter.pictureFiles(document)
        assertThat(files.map { it.name }).containsExactly("Quarterly-review-figure-p1-12.png")
        assertThat(files.single().mimeType).isEqualTo("image/png")
        assertThat(files.single().bytes.contentEquals(document.pages[0].pictures.values.single().png)).isTrue()
    }

    @Test
    fun the_slug_given_to_the_note_and_to_its_pictures_is_the_same() {
        val slug = "custom-slug"
        val linked = MarkdownWriter.write(document, slug)
        assertThat(linked).contains("(custom-slug-figure-p1-12.png)")
        assertThat(MarkdownWriter.pictureFiles(document, slug).single().name).isEqualTo("custom-slug-figure-p1-12.png")
    }

    @Test
    fun a_picture_link_never_contains_a_space() {
        val spaced = MarkdownWriter.write(document, "two words")
        assertThat(spaced).doesNotContain("(two words")
    }

    @Test
    fun the_same_document_is_the_same_note_every_time() {
        assertThat(MarkdownWriter.write(document)).isEqualTo(MarkdownWriter.write(document))
    }
}

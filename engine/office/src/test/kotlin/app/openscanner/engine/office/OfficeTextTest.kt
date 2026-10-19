// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.office

import app.openscanner.engine.ocr.layout.BlockKind
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

/** The shared helpers every writer uses: list markers, runs, levels, slugs, fitting, and the XML and ZIP packaging. */
class OfficeTextTest {
    // ---- List markers ----------------------------------------------------------------------------------------------

    @Test
    fun a_bullet_marker_is_read_as_an_unordered_item() {
        val marker = OfficeText.listMarker("• first")
        assertThat(marker).isNotNull()
        assertThat(marker!!.ordered).isFalse()
        assertThat(marker.text).isEqualTo("first")
    }

    @Test
    fun a_dash_and_an_asterisk_are_bullets_too() {
        assertThat(OfficeText.listMarker("- dash")!!.ordered).isFalse()
        assertThat(OfficeText.listMarker("* star")!!.text).isEqualTo("star")
    }

    @Test
    fun a_number_marker_is_read_as_an_ordered_item() {
        val marker = OfficeText.listMarker("12. twelve")
        assertThat(marker!!.ordered).isTrue()
        assertThat(marker.text).isEqualTo("twelve")
    }

    @Test
    fun a_parenthesised_letter_is_an_ordered_marker() {
        val marker = OfficeText.listMarker("(a) first clause")
        assertThat(marker!!.ordered).isTrue()
        assertThat(marker.text).isEqualTo("first clause")
    }

    @Test
    fun a_marker_needs_a_space_after_it_so_a_word_is_not_a_marker() {
        assertThat(OfficeText.listMarker("1.5 million")).isNull()
        assertThat(OfficeText.listMarker("plain text")).isNull()
        assertThat(OfficeText.listMarker("")).isNull()
    }

    @Test
    fun an_item_block_is_ordered_by_its_first_line() {
        val numbered = Fixtures.block(BlockKind.LIST_ITEM, Fixtures.line("2) two", 0.1f, 0.1f, 0.3f, 0.12f))
        val bullet = Fixtures.block(BlockKind.LIST_ITEM, Fixtures.line("• one", 0.1f, 0.1f, 0.3f, 0.12f))
        assertThat(OfficeText.isOrdered(numbered)).isTrue()
        assertThat(OfficeText.isOrdered(bullet)).isFalse()
        assertThat(OfficeText.isOrdered(Fixtures.block(BlockKind.LIST_ITEM))).isFalse()
    }

    // ---- Runs and text ---------------------------------------------------------------------------------------------

    @Test
    fun a_block_is_one_run_per_line_with_a_space_between_lines() {
        val block = Fixtures.block(
            BlockKind.PARAGRAPH,
            Fixtures.line("a", 0.1f, 0.1f, 0.2f, 0.12f, bold = true),
            Fixtures.line("b", 0.1f, 0.13f, 0.2f, 0.15f),
        )
        assertThat(OfficeText.runs(block)).containsExactly(
            TextRun("a", true),
            TextRun(" ", false),
            TextRun("b", false),
        ).inOrder()
    }

    @Test
    fun a_list_item_run_has_its_marker_taken_off_the_first_line() {
        val block = Fixtures.block(BlockKind.LIST_ITEM, Fixtures.line("• the item", 0.1f, 0.1f, 0.3f, 0.12f))
        assertThat(OfficeText.runs(block)).containsExactly(TextRun("the item", false))
    }

    @Test
    fun a_marker_on_a_paragraph_is_kept_because_only_a_list_says_it() {
        val block = Fixtures.block(BlockKind.PARAGRAPH, Fixtures.line("• kept", 0.1f, 0.1f, 0.3f, 0.12f))
        assertThat(OfficeText.runs(block)).containsExactly(TextRun("• kept", false))
    }

    @Test
    fun plain_text_joins_trimmed_lines_with_a_space() {
        val block = Fixtures.block(
            BlockKind.PARAGRAPH,
            Fixtures.line("  one  ", 0.1f, 0.1f, 0.2f, 0.12f),
            Fixtures.line("two", 0.1f, 0.13f, 0.2f, 0.15f),
        )
        assertThat(OfficeText.plainText(block)).isEqualTo("one two")
    }

    @Test
    fun single_line_turns_every_line_break_into_a_space() {
        assertThat(OfficeText.singleLine("a\n b\r\nc")).isEqualTo("a b c")
        assertThat(OfficeText.singleLine("  padded  ")).isEqualTo("padded")
    }

    // ---- Levels ----------------------------------------------------------------------------------------------------

    @Test
    fun a_heading_level_is_kept_between_one_and_three() {
        assertThat(OfficeText.headingLevel(0)).isEqualTo(1)
        assertThat(OfficeText.headingLevel(2)).isEqualTo(2)
        assertThat(OfficeText.headingLevel(9)).isEqualTo(3)
        assertThat(OfficeText.headingLevel(-4)).isEqualTo(1)
    }

    @Test
    fun a_list_level_is_kept_between_zero_and_the_maximum() {
        assertThat(OfficeText.listLevel(-1)).isEqualTo(0)
        assertThat(OfficeText.listLevel(3)).isEqualTo(3)
        assertThat(OfficeText.listLevel(100)).isEqualTo(OfficeText.MAX_LIST_LEVEL)
    }

    // ---- Names -----------------------------------------------------------------------------------------------------

    @Test
    fun a_picture_name_counts_its_page_and_block_from_one() {
        assertThat(OfficeText.pictureName(2, 5)).isEqualTo("figure-p2-5.png")
    }

    @Test
    fun a_picture_name_with_a_slug_starts_with_it() {
        assertThat(OfficeText.pictureName(2, 5, "notes")).isEqualTo("notes-figure-p2-5.png")
    }

    @Test
    fun a_slug_keeps_letters_and_digits_and_folds_everything_else_into_single_hyphens() {
        assertThat(OfficeText.slug("Quarterly review: Q4!")).isEqualTo("Quarterly-review-Q4")
        assertThat(OfficeText.slug("a   b///c")).isEqualTo("a-b-c")
    }

    @Test
    fun a_slug_of_nothing_is_document() {
        assertThat(OfficeText.slug("!!!")).isEqualTo("document")
        assertThat(OfficeText.slug("")).isEqualTo("document")
    }

    @Test
    fun a_slug_is_at_most_sixty_characters() {
        assertThat(OfficeText.slug("x".repeat(100))).hasLength(60)
    }

    // ---- Fitting ---------------------------------------------------------------------------------------------------

    @Test
    fun a_size_that_already_fits_is_unchanged() {
        assertThat(OfficeText.fit(10f, 20f, 100f, 100f)).isEqualTo(10f to 20f)
    }

    @Test
    fun a_size_too_wide_is_scaled_down_keeping_its_shape() {
        assertThat(OfficeText.fit(100f, 50f, 50f, 50f)).isEqualTo(50f to 25f)
    }

    @Test
    fun a_size_too_tall_is_scaled_by_the_larger_excess() {
        assertThat(OfficeText.fit(40f, 200f, 100f, 100f)).isEqualTo(20f to 100f)
    }

    // ---- XML text --------------------------------------------------------------------------------------------------

    @Test
    fun markup_characters_are_escaped_in_xml_text() {
        assertThat(Xml.text("a<b>&\"'")).isEqualTo("a&lt;b&gt;&amp;&quot;&apos;")
    }

    @Test
    fun characters_xml_cannot_hold_are_dropped_and_tabs_and_newlines_are_kept() {
        assertThat(Xml.text("a\u0001b\tc\nd")).isEqualTo("ab\tc\nd")
        assertThat(Xml.text("x￾y")).isEqualTo("xy")
    }

    @Test
    fun a_supplementary_character_is_kept_whole() {
        assertThat(Xml.text("a😀b")).isEqualTo("a😀b")
    }

    @Test
    fun xml_code_points_follow_the_xml_1_0_ranges() {
        assertThat(Xml.isXmlCodePoint(0x9)).isTrue()
        assertThat(Xml.isXmlCodePoint(0x1F)).isFalse()
        assertThat(Xml.isXmlCodePoint(0xE000)).isTrue()
        assertThat(Xml.isXmlCodePoint(0xFFFE)).isFalse()
        assertThat(Xml.isXmlCodePoint(0x10FFFF)).isTrue()
    }

    // ---- ZIP packaging ---------------------------------------------------------------------------------------------

    @Test
    fun a_zip_keeps_its_entries_in_the_order_given() {
        val bytes = OfficeZip.write(
            listOf(OfficeZip.utf8("first.txt", "1"), OfficeZip.utf8("second.txt", "2"), OfficeZip.utf8("third.txt", "3")),
        )
        assertThat(Fixtures.zipOrder(bytes).map { it.first }).containsExactly("first.txt", "second.txt", "third.txt").inOrder()
    }

    @Test
    fun a_stored_entry_is_not_compressed_and_a_normal_one_is() {
        val bytes = OfficeZip.write(
            listOf(
                OfficeZip.Entry("stored.bin", ByteArray(64) { 7 }, stored = true),
                OfficeZip.Entry("packed.bin", ByteArray(64) { 7 }, stored = false),
            ),
        )
        val methods = Fixtures.zipOrder(bytes).toMap()
        assertThat(methods["stored.bin"]).isEqualTo(0)
        assertThat(methods["packed.bin"]).isEqualTo(8)
    }

    @Test
    fun a_zip_reads_back_every_byte_it_was_given() {
        val payload = ByteArray(1000) { (it * 31).toByte() }
        val bytes = OfficeZip.write(listOf(OfficeZip.Entry("data.bin", payload)))
        assertThat(Fixtures.unzip(bytes).getValue("data.bin").contentEquals(payload)).isTrue()
    }

    @Test
    fun the_same_entries_give_the_same_zip_bytes() {
        val entries = { listOf(OfficeZip.utf8("a.xml", "<a/>"), OfficeZip.utf8("b.xml", "<b/>")) }
        assertThat(OfficeZip.write(entries()).contentEquals(OfficeZip.write(entries()))).isTrue()
    }

    // ---- PNG -------------------------------------------------------------------------------------------------------

    @Test
    fun a_png_starts_with_its_signature_and_an_ihdr_of_the_size_given() {
        val png = PngEncoder.encodeRgba(3, 2, ByteArray(3 * 2 * 4) { 0x80.toByte() })
        val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertThat(png.copyOfRange(0, 8)).isEqualTo(signature)
        // The IHDR chunk follows: length (4), type (4), then width and height as big-endian 32-bit integers.
        assertThat(String(png, 12, 4, Charsets.US_ASCII)).isEqualTo("IHDR")
        assertThat(readInt(png, 16)).isEqualTo(3)
        assertThat(readInt(png, 20)).isEqualTo(2)
        assertThat(png[24].toInt()).isEqualTo(8)
        assertThat(png[25].toInt()).isEqualTo(2)
    }

    @Test
    fun a_png_reads_back_with_the_pixels_given_and_no_alpha() {
        val width = 5
        val height = 3
        val rgba = ByteArray(width * height * 4)
        for (i in 0 until width * height) {
            rgba[i * 4] = (i * 11).toByte()
            rgba[i * 4 + 1] = (i * 23).toByte()
            rgba[i * 4 + 2] = (i * 47).toByte()
            rgba[i * 4 + 3] = 0x00
        }
        val image = ImageIO.read(ByteArrayInputStream(PngEncoder.encodeRgba(width, height, rgba)))
        assertThat(image.width).isEqualTo(width)
        assertThat(image.height).isEqualTo(height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val i = y * width + x
                val expected = ((rgba[i * 4].toInt() and 0xFF) shl 16) or
                    ((rgba[i * 4 + 1].toInt() and 0xFF) shl 8) or
                    (rgba[i * 4 + 2].toInt() and 0xFF)
                assertThat(image.getRGB(x, y) and 0xFFFFFF).isEqualTo(expected)
            }
        }
    }

    @Test
    fun a_picture_of_no_size_or_a_wrong_byte_count_is_refused() {
        assertThrows { PngEncoder.encodeRgba(0, 1, ByteArray(0)) }
        assertThrows { PngEncoder.encodeRgba(2, 2, ByteArray(15)) }
    }

    @Test
    fun an_office_picture_must_have_a_size() {
        assertThrows { OfficePicture(ByteArray(1), 0, 1) }
    }

    @Test
    fun a_page_must_have_a_size() {
        assertThrows {
            OfficePage(0, 0f, 842f, app.openscanner.engine.ocr.layout.PageLayout(0, emptyList(), 1))
        }
    }

    @Test
    fun a_document_must_have_a_page() {
        assertThrows { OfficeDocument("empty", emptyList(), Fixtures.CREATED) }
    }

    private fun readInt(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0xFF) shl 24) or
            ((bytes[at + 1].toInt() and 0xFF) shl 16) or
            ((bytes[at + 2].toInt() and 0xFF) shl 8) or
            (bytes[at + 3].toInt() and 0xFF)

    private fun assertThrows(block: () -> Unit) {
        val thrown = runCatching { block() }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(IllegalArgumentException::class.java)
    }
}

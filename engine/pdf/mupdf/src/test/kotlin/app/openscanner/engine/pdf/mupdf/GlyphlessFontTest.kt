// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.nio.ByteBuffer

class GlyphlessFontTest {
    private val font = GlyphlessFont.program
    private val buffer = ByteBuffer.wrap(font)

    private fun tables(): Map<String, Pair<Int, Int>> {
        val count = buffer.getShort(4).toInt()
        return (0 until count).associate { i ->
            val record = 12 + 16 * i
            val tag = String(font, record, 4, Charsets.US_ASCII).trim()
            tag to (buffer.getInt(record + 8) to buffer.getInt(record + 12))
        }
    }

    @Test
    fun it_is_a_truetype_file_with_the_tables_a_cid_font_needs() {
        assertThat(buffer.getInt(0)).isEqualTo(0x00010000)
        assertThat(tables().keys).containsAtLeast("head", "hhea", "maxp", "hmtx", "loca", "glyf")
    }

    @Test
    fun the_whole_file_checksums_to_the_value_the_head_table_is_balanced_against() {
        var sum = 0
        val view = ByteBuffer.wrap(font)
        while (view.remaining() >= 4) sum += view.int

        assertThat(sum).isEqualTo(0xB1B0AFBA.toInt())
        assertThat(font.size % 4).isEqualTo(0)
    }

    @Test
    fun every_table_lies_inside_the_file_and_starts_on_a_four_byte_boundary() {
        tables().forEach { (tag, place) ->
            val (offset, length) = place
            assertThat(offset % 4).isEqualTo(0)
            assertThat(offset + length).isAtMost(font.size)
            assertThat(length).isAtLeast(0)
            assertThat(tag).isNotEmpty()
        }
    }

    @Test
    fun there_are_two_empty_glyphs() {
        val (maxp, _) = tables().getValue("maxp")
        assertThat(buffer.getShort(maxp + 4).toInt()).isEqualTo(2)
        val (loca, length) = tables().getValue("loca")
        assertThat(length).isEqualTo(12)
        // Every glyph starts and ends at offset zero: nothing to draw.
        for (i in 0..2) assertThat(buffer.getInt(loca + 4 * i)).isEqualTo(0)
    }

    @Test
    fun every_code_maps_to_the_one_glyph_and_extracts_as_itself() {
        assertThat(GlyphlessFont.cidToGid.size).isEqualTo(2 * 65536)
        assertThat(GlyphlessFont.cidToGid[2 * 0x65E5 + 1].toInt()).isEqualTo(1)
        assertThat(String(GlyphlessFont.toUnicode, Charsets.US_ASCII)).contains("<0000> <FFFF> <0000>")
    }

    @Test
    fun the_program_is_small() {
        assertThat(font.size).isLessThan(1024)
    }
}

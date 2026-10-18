// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.tiff

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

class CcittG4EncoderTest {
    private val encoder = CcittG4Encoder()

    /** Packs rows of colours (0 white, 1 black) into the picture's bits, where a 1 bit is white. */
    private fun pack(rows: List<String>): Pair<ByteArray, Int> {
        val columns = rows[0].length
        val stride = (columns + 7) / 8
        val bits = ByteArray(stride * rows.size)
        rows.forEachIndexed { y, row ->
            row.forEachIndexed { x, pixel ->
                if (pixel == 'W') bits[y * stride + (x ushr 3)] = (bits[y * stride + (x ushr 3)].toInt() or (0x80 ushr (x and 7))).toByte()
            }
        }
        return bits to columns
    }

    private fun encode(rows: List<String>): ByteArray {
        val (bits, columns) = pack(rows)
        return encoder.encode(bits, columns, rows.size, (columns + 7) / 8)
    }

    private fun ByteArray.hex(): String = joinToString(" ") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    @Test
    fun a_row_that_is_white_then_black_is_horizontal_mode_with_two_runs() {
        // Horizontal (001), white 4 (1011), black 4 (011), then the two end-of-line codes that end the strip (EOFB).
        // The bits: 001 1011 011 | 000000000001 | 000000000001 | 000000, which is 0011 0110 | 1100 0000 | 0000 0100 | ...
        assertThat(encode(listOf("WWWWBBBB")).hex()).isEqualTo("36 c0 04 00 40")
    }

    @Test
    fun an_all_white_row_is_one_vertical_zero_code_and_the_end_block() {
        // V0 (1) against the imaginary white line, then EOFB.
        assertThat(encode(listOf("WWWWWWWW")).hex()).isEqualTo("80 08 00 80")
    }

    @Test
    fun a_row_identical_to_the_one_above_is_two_vertical_zero_codes() {
        // The first row is horizontal as before. The second is equal to it, so each of its two changes is V0: "1" then "1".
        assertThat(encode(listOf("WWWWBBBB", "WWWWBBBB")).hex()).isEqualTo("36 f0 01 00 10")
    }

    @Test
    fun every_picture_decodes_back_to_its_bits() {
        val random = Random(41)
        repeat(60) {
            val columns = random.nextInt(1, 90)
            val rows = random.nextInt(1, 40)
            val picture = List(rows) { String(CharArray(columns) { if (random.nextBoolean()) 'W' else 'B' }) }
            val (bits, _) = pack(picture)
            val encoded = encoder.encode(bits, columns, rows, (columns + 7) / 8)
            val decoded = TestG4Decoder.decode(encoded, columns, rows)
            assertThat(decoded).isEqualTo(bits)
        }
    }

    @Test
    fun a_text_like_page_with_thin_strokes_round_trips() {
        // Rows of short black strokes on white, like printed text, which is what the scans are.
        val columns = 640
        val random = Random(9)
        val rows = List(120) { y ->
            val row = CharArray(columns) { 'W' }
            if (y % 9 in 2..6) {
                var x = random.nextInt(0, 40)
                while (x < columns - 8) {
                    val width = random.nextInt(1, 8)
                    for (k in x until x + width) row[k] = 'B'
                    x += width + random.nextInt(2, 30)
                }
            }
            String(row)
        }
        val (bits, _) = pack(rows)
        val encoded = encoder.encode(bits, columns, rows.size, (columns + 7) / 8)
        assertThat(TestG4Decoder.decode(encoded, columns, rows.size)).isEqualTo(bits)
        assertThat(encoded.size).isLessThan(bits.size)
    }

    @Test
    fun runs_longer_than_sixty_three_pixels_use_make_up_codes() {
        // A row of 300 white pixels with a 200-pixel black run, then white again: runs of 64 and up are make-up codes.
        val row = "W".repeat(300) + "B".repeat(200) + "W".repeat(124)
        val rows = listOf(row, row, "B".repeat(624))
        val (bits, _) = pack(rows)
        val encoded = encoder.encode(bits, 624, rows.size, (624 + 7) / 8)
        assertThat(TestG4Decoder.decode(encoded, 624, rows.size)).isEqualTo(bits)
    }

    @Test
    fun runs_longer_than_the_largest_make_up_code_repeat_it() {
        // 2560 is the largest make-up code, so a run of 6000 pixels is two of those and a few more make-up codes.
        val columns = 6000
        val rows = listOf("W".repeat(columns), "W".repeat(2600) + "B".repeat(columns - 2600))
        val (bits, _) = pack(rows)
        val encoded = encoder.encode(bits, columns, rows.size, (columns + 7) / 8)
        assertThat(TestG4Decoder.decode(encoded, columns, rows.size)).isEqualTo(bits)
    }

    @Test
    fun a_single_pixel_wide_picture_round_trips() {
        val rows = listOf("W", "B", "W", "W", "B")
        val (bits, _) = pack(rows)
        val encoded = encoder.encode(bits, 1, rows.size, 1)
        assertThat(TestG4Decoder.decode(encoded, 1, rows.size)).isEqualTo(bits)
    }
}

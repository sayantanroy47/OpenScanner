// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.tiff

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.random.Random

class LzwEncoderTest {
    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun ByteArray.hex(): String = joinToString(" ") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    @Test
    fun the_tiff_specification_example_encodes_to_the_bytes_it_lists() {
        // "-----A---B" is the example in TIFF 6.0 (section 13): the codes are 256 45 258 258 65 259 66 257, all nine bits wide.
        val encoded = LzwEncoder().encode("-----A---B".toByteArray(Charsets.US_ASCII))
        assertThat(encoded.hex()).isEqualTo("80 0b 60 50 22 0c 0c 85 01")
    }

    @Test
    fun the_tiff_specification_example_decodes_back() {
        val encoded = bytes(0x80, 0x0B, 0x60, 0x50, 0x22, 0x0C, 0x0C, 0x85, 0x01)
        assertThat(String(TestLzwDecoder.decode(encoded), Charsets.US_ASCII)).isEqualTo("-----A---B")
    }

    @Test
    fun an_empty_strip_is_a_clear_code_and_an_end_code() {
        // 256 then 257, nine bits each: 100000000 100000001, padded with zeros.
        assertThat(LzwEncoder().encode(ByteArray(0)).hex()).isEqualTo("80 40 40")
    }

    @Test
    fun a_single_byte_is_one_code_between_clear_and_end() {
        // 256 (clear), 65 (A), 257 (end), nine bits each. The decoder adds no entry before the end code, so the end is nine bits too.
        val encoded = LzwEncoder().encode(bytes(65))
        assertThat(TestLzwDecoder.decode(encoded)).isEqualTo(bytes(65))
    }

    @Test
    fun a_repeated_pattern_round_trips_and_is_smaller_than_its_input() {
        val input = ByteArray(60_000) { (it % 7).toByte() }
        val encoded = LzwEncoder().encode(input)
        assertThat(encoded.size).isLessThan(input.size / 4)
        assertThat(TestLzwDecoder.decode(encoded)).isEqualTo(input)
    }

    @Test
    fun a_run_of_one_value_round_trips() {
        val input = ByteArray(100_000) { 0x55 }
        assertThat(TestLzwDecoder.decode(LzwEncoder().encode(input))).isEqualTo(input)
    }

    @Test
    fun incompressible_data_fills_the_table_and_round_trips() {
        // Random bytes add a code for almost every byte, so the table fills, the codes widen to twelve bits and a Clear code
        // resets the table several times over.
        val random = Random(20_261_017)
        val input = ByteArray(200_000) { random.nextInt(256).toByte() }
        assertThat(TestLzwDecoder.decode(LzwEncoder().encode(input))).isEqualTo(input)
    }

    @Test
    fun the_encoder_can_be_reused_for_many_strips() {
        val encoder = LzwEncoder()
        val random = Random(7)
        repeat(50) {
            val input = ByteArray(random.nextInt(0, 5_000)) { random.nextInt(4).toByte() }
            assertThat(TestLzwDecoder.decode(encoder.encode(input))).isEqualTo(input)
        }
    }

    @Test
    fun every_length_from_zero_to_forty_round_trips() {
        val random = Random(3)
        for (length in 0..40) {
            val input = ByteArray(length) { random.nextInt(3).toByte() }
            assertThat(TestLzwDecoder.decode(LzwEncoder().encode(input))).isEqualTo(input)
        }
    }

    @Test
    fun the_code_width_grows_at_the_early_change_point() {
        // Long enough that the table passes 511 entries, where the code width changes from nine to ten bits. A decoder that
        // switches a code too early or too late reads garbage from that point on, so the round trip checks the early change.
        val input = ByteArray(2 * 1024) { index -> (index * 37 % 251).toByte() }
        assertThat(TestLzwDecoder.decode(LzwEncoder().encode(input))).isEqualTo(input)
    }
}

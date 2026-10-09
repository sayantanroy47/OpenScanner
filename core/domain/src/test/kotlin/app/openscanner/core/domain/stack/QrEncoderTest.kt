// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stack

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

class QrEncoderTest {
    @Test
    fun reed_solomon_gives_the_remainder_the_standard_gives_for_its_worked_example() {
        // ISO/IEC 18004's tutorial example, "HELLO WORLD" at version 1-M: 16 data codewords and their 10 check codewords.
        val data = intArrayOf(32, 91, 11, 120, 209, 114, 220, 77, 67, 64, 236, 17, 236, 17, 236, 17)
            .map { it.toByte() }.toByteArray()

        val check = QrEncoder.reedSolomon(data, 10).map { it.toInt() and 0xFF }

        assertThat(check).containsExactly(196, 35, 39, 119, 235, 215, 231, 226, 93, 23).inOrder()
    }

    @Test
    fun the_separator_text_is_a_version_one_symbol_with_three_finder_patterns() {
        val code = QrEncoder.encode("OS:SEP", QrEncoder.Ecc.Q)

        assertThat(code.size).isEqualTo(21)
        for ((cx, cy) in listOf(3 to 3, 17 to 3, 3 to 17)) {
            for (dy in -3..3) {
                for (dx in -3..3) {
                    val ring = maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy))
                    assertThat(code[cx + dx, cy + dy]).isEqualTo(ring != 2)
                }
            }
        }
        // The timing pattern runs between the finders, and the one fixed dark module is where the standard puts it.
        assertThat((8..12).map { code[it, 6] }).containsExactly(true, false, true, false, true).inOrder()
        assertThat(code[8, 21 - 8]).isTrue()
    }

    @Test
    fun the_format_information_is_a_valid_codeword_in_both_places_and_names_the_level() {
        for (ecc in QrEncoder.Ecc.entries) {
            val code = QrEncoder.encode("ASN00123", ecc)
            val size = code.size
            fun readFirst(): Int {
                var bits = 0
                for (i in 0..5) bits = bits or ((if (code[8, i]) 1 else 0) shl i)
                bits = bits or ((if (code[8, 7]) 1 else 0) shl 6)
                bits = bits or ((if (code[8, 8]) 1 else 0) shl 7)
                bits = bits or ((if (code[7, 8]) 1 else 0) shl 8)
                for (i in 9..14) bits = bits or ((if (code[14 - i, 8]) 1 else 0) shl i)
                return bits
            }

            fun readSecond(): Int {
                var bits = 0
                for (i in 0..7) bits = bits or ((if (code[size - 1 - i, 8]) 1 else 0) shl i)
                for (i in 8..14) bits = bits or ((if (code[8, size - 15 + i]) 1 else 0) shl i)
                return bits
            }
            assertThat(readSecond()).isEqualTo(readFirst())
            val data = (readFirst() xor 0x5412) ushr 10
            assertThat(data ushr 3).isEqualTo(ecc.formatBits)
            // The ten check bits are the BCH remainder of the five data bits.
            var remainder = data
            for (i in 0 until 10) remainder = (remainder shl 1) xor ((remainder ushr 9) * 0x537)
            assertThat((readFirst() xor 0x5412) and 0x3FF).isEqualTo(remainder)
        }
    }

    @Test
    fun a_longer_text_takes_a_bigger_symbol_and_one_too_long_is_refused() {
        assertThat(QrEncoder.encode("A".repeat(11), QrEncoder.Ecc.Q).size).isEqualTo(21)
        assertThat(QrEncoder.encode("A".repeat(12), QrEncoder.Ecc.Q).size).isEqualTo(25)
        assertThat(QrEncoder.encode("A".repeat(46), QrEncoder.Ecc.Q).size).isEqualTo(33)
        assertThat(QrEncoder.capacity(QrEncoder.Ecc.Q)).isEqualTo(46)
        assertThat(QrEncoder.capacity(QrEncoder.Ecc.M)).isEqualTo(62)
        assertThrows(IllegalArgumentException::class.java) { QrEncoder.encode("A".repeat(47), QrEncoder.Ecc.Q) }
    }

    @Test
    fun the_same_text_always_gives_the_same_symbol() {
        val a = QrEncoder.encode("OS:SEP")
        val b = QrEncoder.encode("OS:SEP")

        assertThat((0 until a.size).all { y -> (0 until a.size).all { x -> a[x, y] == b[x, y] } }).isTrue()
    }

    /**
     * Not a test of anything: when `OS_QR_DUMP` names a folder, writes each symbol there as rows of 0 and 1, so a script
     * with a different reader can decode them (`tools/separators/check_qr.py`). It writes nothing otherwise.
     */
    @Test
    fun the_symbols_can_be_dumped_for_another_reader() {
        val folder = System.getenv("OS_QR_DUMP") ?: return
        File(folder).mkdirs()
        val texts =
            listOf("OS:SEP", "ASN00123", "OS:SEP:printer-7", "https://example.org/a?b=c", "ünïcode ✓", "x".repeat(46))
        texts.forEachIndexed { index, text ->
            for (ecc in QrEncoder.Ecc.entries) {
                val code = runCatching { QrEncoder.encode(text, ecc) }.getOrNull() ?: continue
                val rows = (0 until code.size).joinToString("\n") { y ->
                    (0 until code.size).joinToString("") { x -> if (code[x, y]) "1" else "0" }
                }
                File(folder, "$index-$ecc.txt").writeText(text + "\n" + rows)
            }
        }
    }
}

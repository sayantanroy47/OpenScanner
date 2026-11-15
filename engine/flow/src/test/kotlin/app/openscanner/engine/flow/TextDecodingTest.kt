// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.flow

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.nio.charset.Charset

/** Plain text is read in the encoding its bytes give (FR-CNV-011). Pure Kotlin over `java.nio`, so these run on the host JVM. */
class TextDecodingTest {
    private val cafeUtf8 = "café 中文".toByteArray(Charsets.UTF_8)

    @Test
    fun a_utf8_byte_order_mark_is_read_as_utf8_and_not_printed() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + cafeUtf8

        assertThat(TextDecoding.charsetOf(bytes)).isEqualTo(Charsets.UTF_8)
        assertThat(TextDecoding.decode(bytes)).isEqualTo("café 中文")
    }

    @Test
    fun a_utf16_little_endian_byte_order_mark_is_read_as_utf16le() {
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Hi é".toByteArray(Charsets.UTF_16LE)

        assertThat(TextDecoding.charsetOf(bytes)).isEqualTo(Charsets.UTF_16LE)
        assertThat(TextDecoding.decode(bytes)).isEqualTo("Hi é")
    }

    @Test
    fun a_utf16_big_endian_byte_order_mark_is_read_as_utf16be() {
        val bytes = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "Hi é".toByteArray(Charsets.UTF_16BE)

        assertThat(TextDecoding.charsetOf(bytes)).isEqualTo(Charsets.UTF_16BE)
        assertThat(TextDecoding.decode(bytes)).isEqualTo("Hi é")
    }

    @Test
    fun valid_utf8_without_a_mark_is_utf8() {
        assertThat(TextDecoding.charsetOf(cafeUtf8)).isEqualTo(Charsets.UTF_8)
        assertThat(TextDecoding.decode(cafeUtf8)).isEqualTo("café 中文")
    }

    @Test
    fun plain_ascii_is_utf8() {
        assertThat(TextDecoding.decode("Hello, world.".toByteArray(Charsets.US_ASCII))).isEqualTo("Hello, world.")
    }

    @Test
    fun bytes_that_are_not_utf8_fall_back_to_windows_1252_and_nothing_is_dropped() {
        // "café" as Windows-1252 or Latin-1 is 0xE9 for é, which is not a valid UTF-8 sequence on its own.
        val latin = byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte())

        assertThat(TextDecoding.isValidUtf8(latin)).isFalse()
        assertThat(TextDecoding.charsetOf(latin)).isEqualTo(Charset.forName("windows-1252"))
        assertThat(TextDecoding.decode(latin)).isEqualTo("café")
    }

    @Test
    fun a_legacy_western_file_keeps_its_curly_quotes_and_euro_sign() {
        // Windows-1252 puts curly quotes at 0x93 and 0x94 and the euro sign at 0x80; ISO-8859-1 has control characters there.
        val bytes = byteArrayOf(0x93.toByte(), 0x68, 0x69, 0x94.toByte(), 0x20, 0x80.toByte(), 0x35)

        assertThat(TextDecoding.decode(bytes)).isEqualTo("“hi” €5")
    }

    @Test
    fun a_truncated_multibyte_sequence_is_not_utf8() {
        val truncated = byteArrayOf(0x61, 0xE4.toByte(), 0xB8.toByte())

        assertThat(TextDecoding.isValidUtf8(truncated)).isFalse()
        assertThat(TextDecoding.charsetOf(truncated)).isEqualTo(Charset.forName("windows-1252"))
    }

    @Test
    fun an_empty_file_is_empty_text() {
        assertThat(TextDecoding.decode(ByteArray(0))).isEmpty()
        assertThat(TextDecoding.charsetOf(ByteArray(0))).isEqualTo(Charsets.UTF_8)
    }

    @Test
    fun a_byte_order_mark_alone_is_empty_text() {
        assertThat(TextDecoding.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))).isEmpty()
    }
}

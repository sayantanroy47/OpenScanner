// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.importing

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A file is what its first bytes say, whatever it is called (M1 1.12-03). */
class ImportSnifferTest {
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun ascii(text: String) = text.toByteArray(Charsets.US_ASCII)

    private fun detect(vararg head: ByteArray) = ImportSniffer.detect(head.reduce { a, b -> a + b } + ByteArray(32))

    @Test
    fun the_picture_formats() {
        assertThat(detect(bytes(0xFF, 0xD8, 0xFF, 0xE0))).isEqualTo(ImportFormat.JPEG)
        assertThat(detect(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))).isEqualTo(ImportFormat.PNG)
        assertThat(detect(ascii("RIFF"), bytes(1, 2, 3, 4), ascii("WEBPVP8 "))).isEqualTo(ImportFormat.WEBP)
        assertThat(detect(ascii("BM"), ByteArray(20))).isEqualTo(ImportFormat.BMP)
        assertThat(detect(ascii("GIF89a"))).isEqualTo(ImportFormat.GIF)
        assertThat(detect(ascii("GIF87a"))).isEqualTo(ImportFormat.GIF)
    }

    @Test
    fun heic_and_avif_are_told_apart_by_their_brand() {
        assertThat(detect(bytes(0, 0, 0, 24), ascii("ftypheic"))).isEqualTo(ImportFormat.HEIC)
        assertThat(detect(bytes(0, 0, 0, 24), ascii("ftypmif1"))).isEqualTo(ImportFormat.HEIC)
        assertThat(detect(bytes(0, 0, 0, 24), ascii("ftypavif"))).isEqualTo(ImportFormat.AVIF)
        assertThat(detect(bytes(0, 0, 0, 24), ascii("ftypavis"))).isEqualTo(ImportFormat.AVIF)
        // A video container is not a picture, even though it shares the box structure.
        assertThat(detect(bytes(0, 0, 0, 24), ascii("ftypmp42"))).isEqualTo(ImportFormat.UNKNOWN)
    }

    @Test
    fun the_document_formats() {
        assertThat(detect(ascii("%PDF-1.7"))).isEqualTo(ImportFormat.PDF)
        assertThat(detect(bytes(0x49, 0x49, 0x2A, 0x00))).isEqualTo(ImportFormat.TIFF)
        assertThat(detect(bytes(0x4D, 0x4D, 0x00, 0x2A))).isEqualTo(ImportFormat.TIFF)
        assertThat(ImportFormat.PDF.isDocument).isTrue()
        assertThat(ImportFormat.TIFF.isDocument).isTrue()
        assertThat(ImportFormat.JPEG.isDocument).isFalse()
        assertThat(ImportFormat.JPEG.isPicture).isTrue()
    }

    @Test
    fun anything_else_is_unknown_and_a_short_file_does_not_crash() {
        assertThat(detect(ascii("hello, world"))).isEqualTo(ImportFormat.UNKNOWN)
        assertThat(ImportSniffer.detect(ByteArray(0))).isEqualTo(ImportFormat.UNKNOWN)
        assertThat(ImportSniffer.detect(bytes(0xFF))).isEqualTo(ImportFormat.UNKNOWN)
        assertThat(ImportSniffer.detect(ascii("RIFF"))).isEqualTo(ImportFormat.UNKNOWN)
        assertThat(ImportSniffer.detect(ascii("BM"))).isEqualTo(ImportFormat.UNKNOWN)
    }

    @Test
    fun a_pdf_header_after_a_few_bytes_of_junk_is_still_a_pdf() {
        assertThat(detect(ascii("\r\nX-Junk: 1\r\n"), ascii("%PDF-1.7"))).isEqualTo(ImportFormat.PDF)
    }
}

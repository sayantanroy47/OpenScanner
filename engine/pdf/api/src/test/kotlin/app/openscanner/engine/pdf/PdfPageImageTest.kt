// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class PdfPageImageTest {
    /** SOI, then a start-of-frame segment with [components] components, then EOI. */
    private fun jpeg(sof: Int, components: Int): ByteArray = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(),
        0xFF.toByte(), 0xE0.toByte(), 0x00, 0x04, 0x00, 0x00, // an APP0 segment first, to be skipped
        0xFF.toByte(), sof.toByte(), 0x00, 0x0B, 0x08, 0x00, 0x10, 0x00, 0x10, components.toByte(), 0x01, 0x11, 0x00,
        0xFF.toByte(), 0xD9.toByte(),
    )

    @Test
    fun a_grey_jpeg_has_one_component_and_a_colour_one_three() {
        assertThat(PdfPageImage.jpegComponents(jpeg(0xC0, 1))).isEqualTo(1)
        assertThat(PdfPageImage.jpegComponents(jpeg(0xC0, 3))).isEqualTo(3)
        assertThat(PdfPageImage.jpegComponents(jpeg(0xC2, 1))).isEqualTo(1)
    }

    @Test
    fun bytes_that_are_not_a_jpeg_default_to_colour() {
        assertThat(PdfPageImage.jpegComponents(ByteArray(4))).isEqualTo(3)
        assertThat(PdfPageImage.jpegComponents(jpeg(0xC0, 4))).isEqualTo(3)
    }

    @Test
    fun the_components_are_read_from_the_bytes_by_default() {
        val page = PdfPageImage.Jpeg(jpeg(0xC0, 1), 16, 16, 10f, 10f)

        assertThat(page.components).isEqualTo(1)
    }

    @Test
    fun a_bilevel_page_must_hold_all_its_rows() {
        PdfPageImage.Bilevel(ByteArray(2 * 3), widthPx = 9, heightPx = 3, widthPt = 1f, heightPt = 1f)

        assertThrows(IllegalArgumentException::class.java) {
            PdfPageImage.Bilevel(ByteArray(5), widthPx = 9, heightPx = 3, widthPt = 1f, heightPt = 1f)
        }
    }

    @Test
    fun pages_with_the_same_bytes_are_equal() {
        val a = PdfPageImage.Jpeg(jpeg(0xC0, 3), 1, 1, 1f, 1f)
        val b = PdfPageImage.Jpeg(jpeg(0xC0, 3), 1, 1, 1f, 1f)

        assertThat(a).isEqualTo(b)
        assertThat(a.hashCode()).isEqualTo(b.hashCode())
    }
}

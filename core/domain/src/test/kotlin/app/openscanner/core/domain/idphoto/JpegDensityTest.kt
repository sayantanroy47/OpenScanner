// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.idphoto

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** M1 1.20-02: a photograph or sheet carries its print resolution, so it prints at the true size of the copies. */
class JpegDensityTest {
    /** A start of image, a JFIF header at 1:1 with no units, and an end of image: the shape an encoder writes. */
    private val jfifUnitless = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(),
        0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
        'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0x00,
        0x01, 0x01,
        0x00,
        0x00, 0x01, 0x00, 0x01,
        0x00, 0x00,
        0xFF.toByte(), 0xD9.toByte(),
    )

    private val noHeader = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())

    @Test
    fun an_existing_jfif_header_is_set_to_dots_per_inch_at_the_preset_resolution() {
        val out = JpegDensity.withDpi(jfifUnitless, 300)

        assertThat(out[13].toInt()).isEqualTo(1)
        assertThat(out[14].toInt() and 0xFF).isEqualTo(0x01)
        assertThat(out[15].toInt() and 0xFF).isEqualTo(0x2C)
        assertThat(out[16].toInt() and 0xFF).isEqualTo(0x01)
        assertThat(out[17].toInt() and 0xFF).isEqualTo(0x2C)
    }

    @Test
    fun the_rest_of_the_file_is_left_as_it_was() {
        val out = JpegDensity.withDpi(jfifUnitless, 300)

        assertThat(out.size).isEqualTo(jfifUnitless.size)
        assertThat(out.copyOfRange(18, out.size)).isEqualTo(jfifUnitless.copyOfRange(18, jfifUnitless.size))
        assertThat(out.copyOfRange(0, 13)).isEqualTo(jfifUnitless.copyOfRange(0, 13))
    }

    @Test
    fun a_jpeg_with_no_jfifheader_gets_one_straight_after_the_start_of_image() {
        val out = JpegDensity.withDpi(noHeader, 300)

        assertThat(out.size).isEqualTo(noHeader.size + 18)
        assertThat(out[0].toInt() and 0xFF).isEqualTo(0xFF)
        assertThat(out[1].toInt() and 0xFF).isEqualTo(0xD8)
        assertThat(out[2].toInt() and 0xFF).isEqualTo(0xFF)
        assertThat(out[3].toInt() and 0xFF).isEqualTo(0xE0)
        assertThat(out[5].toInt()).isEqualTo(0x10)
        assertThat(String(out, 6, 4, Charsets.US_ASCII)).isEqualTo("JFIF")
        assertThat(out[13].toInt()).isEqualTo(1)
        assertThat(out[14].toInt() and 0xFF).isEqualTo(0x01)
        assertThat(out[15].toInt() and 0xFF).isEqualTo(0x2C)
        assertThat(out.copyOfRange(out.size - 2, out.size)).isEqualTo(noHeader.copyOfRange(2, 4))
    }

    @Test
    fun a_jfif_header_cut_off_before_its_densities_is_not_written_into() {
        // Sixteen bytes: the identifier and the units are there, the Y density is not.
        val cut = jfifUnitless.copyOfRange(0, 16)

        val out = JpegDensity.withDpi(cut, 300)

        // Treated as a JPEG with no header: a whole one is put in front, and nothing is written past the end.
        assertThat(out.size).isEqualTo(cut.size + 18)
        assertThat(out.copyOfRange(out.size - cut.size + 2, out.size)).isEqualTo(cut.copyOfRange(2, cut.size))
    }

    @Test
    fun bytes_that_are_not_a_jpeg_are_returned_unchanged() {
        val notJpeg = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)

        assertThat(JpegDensity.withDpi(notJpeg, 300)).isEqualTo(notJpeg)
        assertThat(JpegDensity.withDpi(ByteArray(0), 300)).isEqualTo(ByteArray(0))
    }
}

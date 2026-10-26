// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.codec

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The frame-header walk that tells a CMYK JPEG, which the native codec cannot read, from an RGB one. */
class JpegComponentCountTest {
    private fun jpeg(components: Int): ByteArray = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(),
        // An APP0 segment of length 4 to step over.
        0xFF.toByte(), 0xE0.toByte(), 0x00, 0x04, 0x00, 0x00,
        // SOF0: length, precision, height, width, component count.
        0xFF.toByte(), 0xC0.toByte(), 0x00, 0x11, 0x08, 0x00, 0x10, 0x00, 0x10, components.toByte(),
    )

    @Test
    fun the_component_count_is_read_from_the_frame_header() {
        assertThat(componentCount(jpeg(3))).isEqualTo(3)
        assertThat(componentCount(jpeg(4))).isEqualTo(4)
    }

    @Test
    fun a_file_with_no_frame_header_says_unknown() {
        assertThat(componentCount(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte(), 0, 0))).isEqualTo(-1)
    }
}

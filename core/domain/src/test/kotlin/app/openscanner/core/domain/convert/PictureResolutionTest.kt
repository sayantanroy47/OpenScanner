// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.engine.office.PngEncoder
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.nio.ByteBuffer
import java.util.zip.CRC32

/** A saved page picture says the resolution it was drawn at, so it prints at the page's own size (PNG pHYs, JPEG JFIF density). */
class PictureResolutionTest {
    private fun png(): ByteArray = PngEncoder.encodeRgba(2, 2, ByteArray(2 * 2 * 4) { 0x7F })

    /** The JFIF header the platform's JPEG encoder writes, with no unit (0) and a density of 1 by 1, then the end of the image. */
    private fun jfif(): ByteArray = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
        'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0x00,
        0x01, 0x01, 0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00,
        0xFF.toByte(), 0xD9.toByte(),
    )

    @Test
    fun a_png_gets_a_phys_chunk_after_its_header_in_pixels_per_metre() {
        val marked = withResolution(png(), 300)

        assertThat(String(marked, 37, 4, Charsets.US_ASCII)).isEqualTo("pHYs")
        val chunk = ByteBuffer.wrap(marked, 33, 21)
        assertThat(chunk.int).isEqualTo(9)
        chunk.int // the type, read above
        assertThat(chunk.int).isEqualTo(11811)
        assertThat(chunk.int).isEqualTo(11811)
        assertThat(chunk.get().toInt()).isEqualTo(1)
        val crc = CRC32().apply { update(marked, 37, 13) }.value.toInt()
        assertThat(chunk.int).isEqualTo(crc)
        // Everything after the new chunk is the picture as it was.
        assertThat(marked.copyOfRange(54, marked.size).toList()).isEqualTo(png().copyOfRange(33, png().size).toList())
    }

    @Test
    fun a_png_that_already_says_its_resolution_is_left_alone() {
        val once = withResolution(png(), 300)

        assertThat(withResolution(once, 150).toList()).isEqualTo(once.toList())
    }

    @Test
    fun a_jpeg_gets_its_density_in_dots_per_inch() {
        val marked = withResolution(jfif(), 200)

        assertThat(marked[13].toInt()).isEqualTo(1)
        assertThat(((marked[14].toInt() and 0xFF) shl 8) or (marked[15].toInt() and 0xFF)).isEqualTo(200)
        assertThat(((marked[16].toInt() and 0xFF) shl 8) or (marked[17].toInt() and 0xFF)).isEqualTo(200)
        assertThat(marked.size).isEqualTo(jfif().size)
    }

    @Test
    fun anything_else_is_returned_as_it_was() {
        val webp = "RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray(Charsets.ISO_8859_1)

        assertThat(withResolution(webp, 300).toList()).isEqualTo(webp.toList())
        assertThat(withResolution(png(), 0).toList()).isEqualTo(png().toList())
    }

    /** A renderer of one A2 page (420 x 594 mm, 23.39 inches on its long side) that draws to the size asked and the cap given. */
    private val a2 = app.openscanner.engine.pdf.RgbPageRenderer { _, dpi, maxLongEdgePx ->
        val long = 23.386f * dpi
        val scale = if (maxLongEdgePx > 0 && long > maxLongEdgePx) maxLongEdgePx / long else 1f
        val height = Math.round(long * scale)
        val width = Math.round(16.535f * dpi * scale)
        app.openscanner.engine.pdf.RgbPage(width, height, ByteArray(width * height * 3))
    }

    @Test
    fun a_page_cut_down_to_the_long_side_cap_is_tagged_with_the_resolution_it_was_drawn_at() = kotlinx.coroutines.test.runTest {
        // 300 DPI asks for 7016 px; the cap draws 6000, which is 256.6 DPI. Tagged 300, the drawing printed 15 % short of A2. The same
        // at a tenth of the size, so the test holds no 70 MB page: 30 DPI asks for 702 px, a cap of 600 draws it at 25.7 DPI.
        val drawn = a2.renderRgb(0, 30, 600)!!

        assertThat(drawnDpi(a2, 0, 30, 600, drawn)).isIn(25..26)
    }

    @Test
    fun a_page_under_the_cap_keeps_the_resolution_it_was_asked_for() = kotlinx.coroutines.test.runTest {
        val drawn = a2.renderRgb(0, 20, 600)!!

        assertThat(drawnDpi(a2, 0, 20, 600, drawn)).isEqualTo(20)
    }
}

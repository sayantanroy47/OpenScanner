// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.idphoto

import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/** A12c-312 and A12c-316: the Lanczos resampler anti-aliases a shrink and follows a ramp on an enlargement; the cap keeps the aspect. */
class IdPhotoResampleTest {
    private fun image(width: Int, height: Int, pixel: (Int, Int) -> Int): PixelImage {
        val rgb = ByteArray(width * height * PixelImage.CHANNELS)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val value = pixel(x, y)
                val at = (y * width + x) * PixelImage.CHANNELS
                rgb[at] = ((value shr 16) and 0xFF).toByte()
                rgb[at + 1] = ((value shr 8) and 0xFF).toByte()
                rgb[at + 2] = (value and 0xFF).toByte()
            }
        }
        return PixelImage(width, height, rgb)
    }

    private fun grey(level: Int): Int = (level shl 16) or (level shl 8) or level

    @Test
    fun a_flat_picture_resamples_to_the_same_colour_everywhere_inside_the_crop() {
        val source = image(400, 300) { _, _ -> 0x4080C0 }

        val out = IdPhotoRenderer.resample(source, CropRect(40f, 30f, 320f, 240f), 97, 73, fill = 0xFFFFFF)

        for (y in 0 until out.height) {
            for (x in 0 until out.width) {
                assertThat(out.red(x, y)).isEqualTo(0x40)
                assertThat(out.green(x, y)).isEqualTo(0x80)
                assertThat(out.blue(x, y)).isEqualTo(0xC0)
            }
        }
    }

    @Test
    fun a_stripe_finer_than_the_output_can_hold_is_removed_not_folded_into_a_false_pattern() {
        // A stripe of period 2.3 source pixels, shrunk 7.3 times: the output cannot show it, so a flat row is the right answer.
        val source = image(1200, 20) { x, _ -> grey((128 + 100 * kotlin.math.sin(2 * Math.PI * x / 2.3)).toInt()) }

        val out = IdPhotoRenderer.resample(source, CropRect(0f, 0f, 1200f, 20f), 164, 20, fill = 0)

        val row = (4 until 160).map { out.red(it, 10).toDouble() }
        val mean = row.average()
        val spread = sqrt(row.sumOf { (it - mean) * (it - mean) } / row.size)
        assertThat(spread).isLessThan(2.0)
    }

    @Test
    fun an_enlarged_ramp_is_followed_between_its_source_pixels_not_stepped() {
        // Twenty levels per source pixel, enlarged twice. The output pixel 10 sits at source position 5.25, so the ramp reads 95.
        val source = image(10, 9) { x, _ -> grey(20 * x) }

        val out = IdPhotoRenderer.resample(source, CropRect(0f, 0f, 10f, 9f), 20, 9, fill = 0)

        assertThat(abs(out.red(10, 4) - 95)).isAtMost(1)
        assertThat(out.red(10, 4)).isEqualTo(out.green(10, 4))
    }

    @Test
    fun a_picture_within_the_cap_is_returned_as_it_is_and_a_larger_one_is_averaged_in_whole_blocks() {
        val small = image(8, 2) { x, _ -> grey(x * 10) }
        assertThat(IdPhotoRenderer.capLongEdge(small, 8)).isSameInstanceAs(small)

        val capped = IdPhotoRenderer.capLongEdge(small, 4)

        assertThat(capped.width).isEqualTo(4)
        assertThat(capped.height).isEqualTo(1)
        assertThat(capped.red(0, 0)).isEqualTo(5)
        assertThat(capped.red(1, 0)).isEqualTo(25)
        assertThat(capped.red(2, 0)).isEqualTo(45)
        assertThat(capped.red(3, 0)).isEqualTo(65)
    }
}

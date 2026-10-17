// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.signature

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SignatureBitmapTest {
    @Test
    fun a_picture_needs_positive_size_and_one_pixel_per_slot() {
        assertThat(runCatching { SignatureBitmap(0, 4, IntArray(0)) }.isFailure).isTrue()
        assertThat(runCatching { SignatureBitmap(2, 2, IntArray(3)) }.isFailure).isTrue()
    }

    @Test
    fun argb_packs_and_clamps_its_channels() {
        val packed = SignatureBitmap.argb(alpha = 300, red = -5, green = 128, blue = 255)
        assertThat(packed ushr 24).isEqualTo(255)
        assertThat((packed shr 16) and 0xFF).isEqualTo(0)
        assertThat((packed shr 8) and 0xFF).isEqualTo(128)
        assertThat(packed and 0xFF).isEqualTo(255)
    }

    @Test
    fun alpha_and_colour_read_back_per_pixel() {
        val picture = SignatureBitmap(2, 1, intArrayOf(SignatureBitmap.argb(200, 1, 2, 3), SignatureBitmap.argb(0, 9, 9, 9)))
        assertThat(picture.alphaAt(0, 0)).isEqualTo(200)
        assertThat(picture.colourAt(0, 0)).isEqualTo(0x010203)
        assertThat(picture.alphaAt(1, 0)).isEqualTo(0)
        assertThat(picture.isBlank()).isFalse()
        assertThat(SignatureBitmap.transparent(3, 3).isBlank()).isTrue()
    }

    @Test
    fun cropping_keeps_the_ink_box_and_adds_the_margin_within_the_picture() {
        val width = 10
        val height = 8
        val pixels = IntArray(width * height)
        // Ink at x 3..5, y 2..4.
        for (y in 2..4) for (x in 3..5) pixels[y * width + x] = SignatureBitmap.argb(255, 0, 0, 0)
        val cropped = SignatureBitmap(width, height, pixels).cropToInk(marginPx = 1)!!
        // x 2..6 and y 1..5 with the margin: 5 by 5.
        assertThat(cropped.width).isEqualTo(5)
        assertThat(cropped.height).isEqualTo(5)
        assertThat(cropped.alphaAt(1, 1)).isEqualTo(255)
        assertThat(cropped.alphaAt(0, 0)).isEqualTo(0)
    }

    @Test
    fun a_margin_is_clipped_at_the_picture_edge() {
        val pixels = IntArray(4 * 4)
        pixels[0] = SignatureBitmap.argb(255, 0, 0, 0)
        val cropped = SignatureBitmap(4, 4, pixels).cropToInk(marginPx = 10)!!
        assertThat(cropped.width).isEqualTo(4)
        assertThat(cropped.height).isEqualTo(4)
    }

    @Test
    fun faint_pixels_below_the_threshold_do_not_count_as_ink() {
        val pixels = IntArray(4) { SignatureBitmap.argb(3, 0, 0, 0) }
        assertThat(SignatureBitmap(2, 2, pixels).cropToInk()).isNull()
        assertThat(SignatureBitmap(2, 2, pixels).cropToInk(minAlpha = 2)).isNotNull()
    }

    @Test
    fun equal_pictures_are_equal() {
        val a = SignatureBitmap(1, 2, intArrayOf(1, 2))
        val b = SignatureBitmap(1, 2, intArrayOf(1, 2))
        assertThat(a).isEqualTo(b)
        assertThat(a.hashCode()).isEqualTo(b.hashCode())
        assertThat(a.aspect).isWithin(0.0001f).of(0.5f)
    }
}

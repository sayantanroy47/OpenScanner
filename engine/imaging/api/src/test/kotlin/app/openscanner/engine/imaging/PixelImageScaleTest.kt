// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A picture shrunk to a long-edge bound keeps its shape and averages what each new pixel covers (A12c-316). */
class PixelImageScaleTest {
    @Test
    fun a_picture_that_fits_is_the_same_picture() {
        val image = PixelImage.filled(4, 2, 10, 20, 30)

        assertThat(image.scaledToLongEdge(4)).isSameInstanceAs(image)
        assertThat(image.scaledToLongEdge(0)).isSameInstanceAs(image)
    }

    @Test
    fun a_picture_is_shrunk_to_the_bound_keeping_its_shape() {
        val scaled = PixelImage.filled(400, 100, 1, 2, 3).scaledToLongEdge(40)

        assertThat(scaled.width to scaled.height).isEqualTo(40 to 10)
        assertThat(Triple(scaled.red(5, 5), scaled.green(5, 5), scaled.blue(5, 5))).isEqualTo(Triple(1, 2, 3))
    }

    @Test
    fun each_new_pixel_is_the_average_of_the_pixels_it_covers() {
        // A 4 x 2 picture of black and white columns, halved: each new pixel covers one black and one white column.
        val image = PixelImage(4, 2, ByteArray(4 * 2 * PixelImage.CHANNELS))
        for (y in 0 until 2) for (x in 0 until 4) if (x % 2 == 1) image.set(x, y, 255, 255, 255)

        val half = image.scaledToLongEdge(2)

        assertThat(half.width to half.height).isEqualTo(2 to 1)
        assertThat(half.grey(0, 0)).isEqualTo(128)
        assertThat(half.grey(1, 0)).isEqualTo(128)
    }
}

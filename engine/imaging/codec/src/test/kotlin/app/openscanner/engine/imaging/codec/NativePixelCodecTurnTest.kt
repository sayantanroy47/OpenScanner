// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.codec

import androidx.exifinterface.media.ExifInterface
import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** A camera picture's EXIF turn applied after decoding, so every reader of pixels gets it upright. */
class NativePixelCodecTurnTest {
    /** 3 x 2, each pixel's red value its index: 0 1 2 / 3 4 5. */
    private val image = PixelImage(3, 2, ByteArray(18) { i -> if (i % 3 == 0) (i / 3).toByte() else 0 })

    private fun reds(image: PixelImage): List<List<Int>> =
        (0 until image.height).map { y -> (0 until image.width).map { x -> image.red(x, y) } }

    @Test
    fun a_quarter_turn_clockwise_puts_the_left_column_on_top() {
        val turned = NativePixelCodec.turned(image, 90)

        assertThat(turned.width).isEqualTo(2)
        assertThat(turned.height).isEqualTo(3)
        assertThat(reds(turned)).isEqualTo(listOf(listOf(3, 0), listOf(4, 1), listOf(5, 2)))
    }

    @Test
    fun half_and_three_quarter_turns_and_none() {
        assertThat(reds(NativePixelCodec.turned(image, 180))).isEqualTo(listOf(listOf(5, 4, 3), listOf(2, 1, 0)))
        val threeQuarters = NativePixelCodec.turned(image, 270)
        assertThat(reds(threeQuarters)).isEqualTo(listOf(listOf(2, 5), listOf(1, 4), listOf(0, 3)))
        assertThat(NativePixelCodec.turned(image, 0)).isSameInstanceAs(image)
    }

    @Test
    fun the_mirror_orientations_flip_the_picture_the_way_the_android_decoder_does() {
        assertThat(reds(NativePixelCodec.oriented(image, ExifInterface.ORIENTATION_FLIP_HORIZONTAL)))
            .isEqualTo(listOf(listOf(2, 1, 0), listOf(5, 4, 3)))
        assertThat(reds(NativePixelCodec.oriented(image, ExifInterface.ORIENTATION_FLIP_VERTICAL)))
            .isEqualTo(listOf(listOf(3, 4, 5), listOf(0, 1, 2)))
    }

    @Test
    fun transpose_and_transverse_turn_a_quarter_and_then_mirror() {
        val transposed = NativePixelCodec.oriented(image, ExifInterface.ORIENTATION_TRANSPOSE)
        assertThat(transposed.width).isEqualTo(2)
        assertThat(transposed.height).isEqualTo(3)
        assertThat(reds(transposed)).isEqualTo(listOf(listOf(0, 3), listOf(1, 4), listOf(2, 5)))

        val transverse = NativePixelCodec.oriented(image, ExifInterface.ORIENTATION_TRANSVERSE)
        assertThat(reds(transverse)).isEqualTo(listOf(listOf(5, 2), listOf(4, 1), listOf(3, 0)))
    }

    @Test
    fun a_normal_or_unknown_orientation_leaves_the_picture_alone() {
        assertThat(NativePixelCodec.oriented(image, ExifInterface.ORIENTATION_NORMAL)).isSameInstanceAs(image)
        assertThat(NativePixelCodec.oriented(image, ExifInterface.ORIENTATION_UNDEFINED)).isSameInstanceAs(image)
    }
}

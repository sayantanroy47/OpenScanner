// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging

import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.Quad
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The pixel operations' defaults (A2-D05): an engine that keeps no pixels of its own runs its byte operations on the picture's
 * bytes, and a picture it had nothing to do with comes back as the same picture.
 */
class PagePixelsTest {
    /** An engine that works on bytes only: every operation appends one byte, except a rotate by 0, which hands the input back. */
    private class BytesOnly : ImageOps {
        override val engineVersion: String = "bytes-1"
        private fun plus(jpeg: ByteArray, marker: Int) = WarpResult(jpeg + byteArrayOf(marker.toByte()), 4, 2)

        override suspend fun warp(jpeg: ByteArray, quad: Quad, outWidthPx: Int) = plus(jpeg, 1)
        override suspend fun analyse(jpeg: ByteArray) = PageAnalysis(1, 1, jpeg, jpeg, jpeg)
        override suspend fun rotate(jpeg: ByteArray, degrees: Int) =
            if (degrees == 0) WarpResult(jpeg, 0, 0) else plus(jpeg, 2)
        override suspend fun straighten(jpeg: ByteArray, degrees: Float) = plus(jpeg, 3)
        override suspend fun applyFilter(jpeg: ByteArray, filter: FilterRef, adjust: Adjustments) = plus(jpeg, 4)
        override suspend fun compose(jpeg: ByteArray, pageSize: PageSize) = plus(jpeg, 5)
        override suspend fun composeSheet(widthPx: Int, heightPx: Int, pieces: List<SheetPiece>) = plus(ByteArray(0), 6)
        override suspend fun reencode(jpeg: ByteArray, maxLongEdgePx: Int, quality: Int) = plus(jpeg, 7)
        override suspend fun bilevel(jpeg: ByteArray, maxLongEdgePx: Int) = BilevelResult(ByteArray(0), 0, 0)
        override suspend fun redact(jpeg: ByteArray, regions: List<RedactRegion>) = plus(jpeg, 8)
        override suspend fun thumbnail(jpeg: ByteArray, maxEdgePx: Int) = plus(jpeg, 9)
    }

    private val ops = BytesOnly()

    @Test
    fun an_opened_picture_is_its_bytes_and_encoding_it_returns_them_as_they_are() {
        val jpeg = byteArrayOf(1, 2, 3)
        val opened = ops.open(jpeg)

        assertThat(opened.encode(50)).isSameInstanceAs(jpeg)
        assertThat(opened.widthPx).isEqualTo(0)
    }

    @Test
    fun the_default_pixel_operations_run_the_byte_operations_in_order() = runTest {
        val start = ops.open(byteArrayOf(0))

        val warped = ops.warpNative(start, Quad.FULL)
        val turned = ops.rotate(warped, 90)
        val filtered = ops.applyFilter(turned, FilterRef("magic_color"), Adjustments())
        val composed = ops.compose(filtered, PageSize())

        assertThat(composed.encode(92)).isEqualTo(byteArrayOf(0, 1, 2, 4, 5))
        assertThat(composed.widthPx to composed.heightPx).isEqualTo(4 to 2)
    }

    @Test
    fun an_operation_that_hands_its_input_back_returns_the_same_picture() = runTest {
        val start = ops.open(byteArrayOf(0))

        assertThat(ops.rotate(start, 0)).isSameInstanceAs(start)
    }

    @Test
    fun a_picture_held_as_pixels_reaches_a_byte_engine_encoded_near_losslessly() = runTest {
        val asked = mutableListOf<Int>()
        val held = object : PagePixels {
            override val widthPx = 3
            override val heightPx = 3
            override fun encode(quality: Int): ByteArray = byteArrayOf(7).also { asked += quality }
            override fun close() = Unit
        }

        val out = ops.straighten(held, 1.5f)

        assertThat(asked).containsExactly(HANDOFF_QUALITY)
        assertThat(out.encode(92)).isEqualTo(byteArrayOf(7, 3))
    }

    @Test
    fun a_picture_held_as_pixels_is_encoded_by_its_codec_at_the_asked_quality_and_reads_back_as_pixels() {
        val codec = object : PixelCodec {
            val asked = mutableListOf<Int>()

            override fun decode(jpeg: ByteArray): PixelImage? = null

            override fun encode(image: PixelImage, quality: Int): ByteArray? {
                asked += quality
                return byteArrayOf(image.width.toByte())
            }
        }
        val image = PixelImage.filled(3, 2, 1, 2, 3)
        val held = PixelImagePixels(image, codec)

        assertThat(held.encode(70)).isEqualTo(byteArrayOf(3))
        assertThat(codec.asked).containsExactly(70)
        assertThat(held.toPixelImage()).isSameInstanceAs(image)
        assertThat(held.widthPx to held.heightPx).isEqualTo(3 to 2)
        // A picture still encoded has no pixels to read: its caller decodes its bytes.
        assertThat(ops.open(byteArrayOf(1)).toPixelImage()).isNull()
    }

    @Test
    fun an_engine_without_its_own_pixel_threshold_says_so() = runTest {
        val thrown = runCatching { ops.bilevel(PixelImage.filled(2, 2, 255, 255, 255), 100) }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(UnsupportedOperationException::class.java)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.native

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.common.DefaultAppDispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/**
 * What an export does to a page to meet a size (M1 1.11-06): scale it and encode it again, or turn it into one bit per
 * pixel. Both on the device, on a page lit unevenly with ruled ink, which is where a global threshold would fail.
 */
@RunWith(AndroidJUnit4::class)
class ExportOpsDeviceTest {
    private fun page(width: Int = 1200, height: Int = 1600): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val ink = y % 40 in 0..5 && x in 120..width - 120 && y in 160..height - 160
                // Lit from the left: the dark side of the paper is as dark as mid-grey.
                val light = 0.55f + 0.45f * x / width
                val level = if (ink) 35 else 235
                val shade = (level * light).toInt()
                bitmap.setPixel(x, y, Color.rgb(shade, shade, shade))
            }
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
    }

    private fun ops() = AndroidImageOps(DefaultAppDispatchers())

    @Test
    fun reencoding_scales_to_the_long_edge_and_makes_a_smaller_file() = runBlocking {
        val source = page()

        val result = ops().reencode(source, maxLongEdgePx = 800, quality = 60)

        assertEquals(800, maxOf(result.widthPx, result.heightPx))
        assertEquals(600, minOf(result.widthPx, result.heightPx))
        assertTrue("${result.jpeg.size} is not smaller than ${source.size}", result.jpeg.size < source.size)
        val decoded = BitmapFactory.decodeByteArray(result.jpeg, 0, result.jpeg.size)
        assertEquals(result.widthPx, decoded.width)
    }

    @Test
    fun a_lower_quality_alone_keeps_the_size_and_shrinks_the_file() = runBlocking {
        val source = page()

        val result = ops().reencode(source, maxLongEdgePx = 4000, quality = 50)

        assertEquals(1200, result.widthPx)
        assertEquals(1600, result.heightPx)
        assertTrue(result.jpeg.size < source.size)
    }

    @Test
    fun bilevel_is_black_ink_on_white_paper_even_where_the_light_is_poor() = runBlocking {
        val result = ops().bilevel(page(), maxLongEdgePx = 1600)

        val stride = (result.widthPx + 7) / 8
        assertEquals(1200, result.widthPx)
        assertEquals(1600, result.heightPx)
        assertEquals(stride * result.heightPx, result.bits.size)
        fun white(x: Int, y: Int) = (result.bits[y * stride + x / 8].toInt() and (0x80 shr (x % 8))) != 0
        // Paper is white on both the bright and the dark side, which a single global threshold would not manage.
        assertTrue("bright paper", white(1100, 100))
        assertTrue("dark paper", white(150, 100))
        assertTrue("paper between the rules, dark side", white(200, 200 + 20))
        // Ink is black, on both sides.
        assertTrue("ink on the dark side", !white(200, 162))
        assertTrue("ink on the bright side", !white(1000, 162))
    }

    @Test
    fun bilevel_is_scaled_to_the_long_edge_and_most_of_a_text_page_is_white() = runBlocking {
        val result = ops().bilevel(page(), maxLongEdgePx = 800)

        assertEquals(800, maxOf(result.widthPx, result.heightPx))
        val whiteBits = result.bits.sumOf { Integer.bitCount(it.toInt() and 0xFF) }
        val total = result.bits.size * 8
        assertTrue("a text page is mostly paper: ${whiteBits * 100 / total}% white", whiteBits * 100 / total > 85)
    }

    @Test
    fun something_that_is_not_a_jpeg_gives_an_empty_bilevel_result_and_not_a_crash() = runBlocking {
        val result = ops().bilevel(byteArrayOf(1, 2, 3), maxLongEdgePx = 800)

        assertEquals(0, result.widthPx)
        assertEquals(0, result.bits.size)
    }
}

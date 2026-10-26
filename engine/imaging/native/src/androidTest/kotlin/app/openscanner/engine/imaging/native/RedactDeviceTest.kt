// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.native

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.engine.imaging.RedactRegion
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/**
 * Raster redaction on the device (FR-AI-018, FR-SND-018): a region is painted over in the picture itself, so what was under
 * it is gone from the bytes, and the rest of the page is left as it was.
 *
 * Written for the device lane and not run in the host pass, which has no Bitmap.
 */
@RunWith(AndroidJUnit4::class)
class RedactDeviceTest {
    /** A white page of [width] by [height] with one dark block, where a number would be written. */
    private fun page(width: Int = 800, height: Int = 1000): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        for (y in 50 until 150) {
            for (x in 60 until 300) {
                bitmap.setPixel(x, y, Color.BLACK)
            }
        }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
    }

    private fun ops() = AndroidImageOps(DefaultAppDispatchers())

    @Test
    fun the_region_comes_out_black_and_a_pixel_far_from_it_stays_white() = runBlocking {
        // The block sits inside the region, which covers 40 to 320 by 50 to 200 of an 800 by 1000 page.
        val result = ops().redact(page(), listOf(RedactRegion(0.05f, 0.05f, 0.4f, 0.2f)))

        val decoded = BitmapFactory.decodeByteArray(result.jpeg, 0, result.jpeg.size)
        assertEquals(800, decoded.width)
        assertEquals(1000, decoded.height)
        // A pixel inside the region is black; the JPEG's ringing is a few levels at most.
        assertTrue(Color.red(decoded.getPixel(180, 120)) < 40)
        // A pixel far from the region is still white.
        assertTrue(Color.red(decoded.getPixel(700, 900)) > 220)
    }

    @Test
    fun a_pixel_the_region_only_partly_covers_is_painted_too() = runBlocking {
        // The left edge is at 40.7 pixels, so pixel 40 is only 30 per cent inside the region and its centre lies outside it.
        // Rounded outward the region starts at 40, so that pixel is black and none of the covered content survives.
        val result = ops().redact(page(), listOf(RedactRegion(0.050875f, 0.05f, 0.4f, 0.2f)))

        val decoded = BitmapFactory.decodeByteArray(result.jpeg, 0, result.jpeg.size)
        assertTrue(Color.red(decoded.getPixel(40, 120)) < 40)
    }

    @Test
    fun a_region_over_white_paper_leaves_the_ink_beside_it_as_it_was() = runBlocking {
        // The region covers 640 to 760 by 800 to 950: white paper. The block at the top left is outside it.
        val result = ops().redact(page(), listOf(RedactRegion(0.8f, 0.8f, 0.95f, 0.95f)))

        val decoded = BitmapFactory.decodeByteArray(result.jpeg, 0, result.jpeg.size)
        assertTrue(Color.red(decoded.getPixel(700, 900)) > 220)
        assertTrue(Color.red(decoded.getPixel(180, 120)) < 40)
    }

    @Test
    fun a_region_outside_the_page_is_refused() = runBlocking {
        val failed = runCatching { ops().redact(page(), listOf(RedactRegion(0.5f, 0f, 1.5f, 1f))) }

        assertTrue(failed.isFailure)
    }

    @Test
    fun a_picture_that_cannot_be_decoded_is_refused_rather_than_returned_unredacted() = runBlocking {
        val failed = runCatching { ops().redact(byteArrayOf(1, 2, 3), listOf(RedactRegion(0f, 0f, 1f, 1f))) }

        assertTrue(failed.isFailure)
    }
}

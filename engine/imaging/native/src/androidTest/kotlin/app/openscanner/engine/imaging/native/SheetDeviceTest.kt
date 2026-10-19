// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.native

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.engine.imaging.SheetPiece
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/**
 * Two cards on an A4 sheet come out at the size they were asked to be (M1 1.7-03).
 *
 * The sheet is built the way the capture mode builds it - an ID-1 card's front above its back at 200 dpi, each 85.6 x 54
 * mm - and then measured the way a person would: the extent of the non-white area, in millimetres. A card that
 * measured 80 mm would be a copy a bank refuses.
 */
@RunWith(AndroidJUnit4::class)
class SheetDeviceTest {
    private val ops = AndroidImageOps(DefaultAppDispatchers())

    private fun solid(colour: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(400, 252, Bitmap.Config.ARGB_8888).apply { eraseColor(colour) }
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
    }

    private fun mmToPx(mm: Float) = Math.round(mm / 25.4f * 200)

    @Test
    fun each_side_measures_85_6_by_54_millimetres_on_an_a4_sheet() {
        val left = mmToPx(62.2f)
        val pieces = listOf(
            SheetPiece(solid(Color.rgb(200, 30, 30)), left, mmToPx(40f), mmToPx(85.6f), mmToPx(54f)),
            SheetPiece(solid(Color.rgb(30, 30, 200)), left, mmToPx(114f), mmToPx(85.6f), mmToPx(54f)),
        )

        val result = runBlocking { ops.composeSheet(mmToPx(210f), mmToPx(297f), pieces) }

        assertEquals(1654, result.widthPx)
        assertEquals(2339, result.heightPx)
        val sheet = BitmapFactory.decodeByteArray(result.jpeg, 0, result.jpeg.size)
        assertEquals(1654, sheet.width)

        val red = extent(sheet) { Color.red(it) > 150 && Color.blue(it) < 100 }
        val blue = extent(sheet) { Color.blue(it) > 150 && Color.red(it) < 100 }
        assertEquals(85.6f, red.widthMm, 0.6f)
        assertEquals(54f, red.heightMm, 0.6f)
        assertEquals(85.6f, blue.widthMm, 0.6f)
        assertEquals(54f, blue.heightMm, 0.6f)
        // Front above back, with the gap between them.
        assertTrue(blue.topMm - (red.topMm + red.heightMm) > 15f)
    }

    @Test
    fun everything_outside_the_pieces_is_paper_white() {
        val pieces = listOf(SheetPiece(solid(Color.BLACK), 600, 800, 300, 200))

        val result = runBlocking { ops.composeSheet(1654, 2339, pieces) }
        val sheet = BitmapFactory.decodeByteArray(result.jpeg, 0, result.jpeg.size)

        assertTrue(Color.red(sheet.getPixel(50, 50)) > 245)
        assertTrue(Color.red(sheet.getPixel(1600, 2300)) > 245)
        assertTrue(Color.red(sheet.getPixel(750, 900)) < 20)
    }

    @Test
    fun a_piece_that_is_not_a_picture_leaves_its_place_blank_and_the_rest_stands() {
        val pieces = listOf(
            SheetPiece(byteArrayOf(1, 2, 3), 100, 100, 300, 200),
            SheetPiece(solid(Color.BLACK), 600, 800, 300, 200),
        )

        val result = runBlocking { ops.composeSheet(1654, 2339, pieces) }
        val sheet = BitmapFactory.decodeByteArray(result.jpeg, 0, result.jpeg.size)

        assertTrue(Color.red(sheet.getPixel(200, 200)) > 245)
        assertTrue(Color.red(sheet.getPixel(750, 900)) < 20)
    }

    private class Extent(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val widthMm get() = (right - left + 1) / 200f * 25.4f
        val heightMm get() = (bottom - top + 1) / 200f * 25.4f
        val topMm get() = top / 200f * 25.4f
    }

    private fun extent(bitmap: Bitmap, matches: (Int) -> Boolean): Extent {
        var left = bitmap.width
        var top = bitmap.height
        var right = -1
        var bottom = -1
        for (y in 0 until bitmap.height step 2) {
            for (x in 0 until bitmap.width step 2) {
                if (matches(bitmap.getPixel(x, y))) {
                    if (x < left) left = x
                    if (x > right) right = x
                    if (y < top) top = y
                    if (y > bottom) bottom = y
                }
            }
        }
        return Extent(left, top, right, bottom)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.native

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * A page photographed at an angle comes out rectangular (M1 1.5-09).
 *
 * The scene is built the other way round from the app: a flat 210 x 297 "page" with a thick black border and a diagonal
 * cross is *drawn onto a photograph through a perspective matrix*, and the four places its corners landed are the quad
 * the app is given. Warping that quad back must give a flat page again: the border on the outside edge on all four sides,
 * the cross corner to corner, the aspect ratio of an A4 sheet. Nothing about the page's shape is told to the warp.
 */
@RunWith(AndroidJUnit4::class)
class WarpDeviceTest {
    private val ops = AndroidImageOps(DefaultAppDispatchers())

    private val photoWidth = 1600
    private val photoHeight = 1200

    /**
     * The four pixel positions a tilted A4 lands on, in clockwise order from the top-left, from a real pinhole camera:
     * a 210 x 297 mm sheet turned 25 degrees about the vertical and 20 about the horizontal, 600 mm away, seen with a
     * 1200 px focal length. They are not picked by eye, because four arbitrary points are a valid homography of *some*
     * rectangle but not of an A4 sheet through a camera, and the warp is only expected to recover the latter.
     */
    private val corners: FloatArray = run {
        val yaw = Math.toRadians(25.0)
        val pitch = Math.toRadians(20.0)
        listOf(-105.0 to -148.5, 105.0 to -148.5, 105.0 to 148.5, -105.0 to 148.5).flatMap { (px, py) ->
            val x = px * cos(yaw)
            var z = -px * sin(yaw)
            val y = py * cos(pitch) - z * sin(pitch)
            z = py * sin(pitch) + z * cos(pitch) + 600.0
            listOf((1200.0 * x / z + photoWidth / 2).toFloat(), (1200.0 * y / z + photoHeight / 2).toFloat())
        }.toFloatArray()
    }

    private fun photograph(): ByteArray {
        val page = Bitmap.createBitmap(420, 594, Bitmap.Config.ARGB_8888)
        Canvas(page).apply {
            drawColor(Color.WHITE)
            val paint = Paint().apply {
                color = Color.BLACK
                style = Paint.Style.STROKE
                strokeWidth = 24f
            }
            drawRect(12f, 12f, 408f, 582f, paint)
            paint.strokeWidth = 10f
            drawLine(0f, 0f, 420f, 594f, paint)
        }
        val photo = Bitmap.createBitmap(photoWidth, photoHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(photo)
        canvas.drawColor(Color.rgb(90, 80, 70))
        val matrix = Matrix()
        val source = floatArrayOf(0f, 0f, 420f, 0f, 420f, 594f, 0f, 594f)
        assertTrue(matrix.setPolyToPoly(source, 0, corners, 0, 4))
        canvas.drawBitmap(page, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        return ByteArrayOutputStream().also { photo.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
    }

    private val quad = Quad(
        Point(corners[0] / photoWidth, corners[1] / photoHeight),
        Point(corners[2] / photoWidth, corners[3] / photoHeight),
        Point(corners[4] / photoWidth, corners[5] / photoHeight),
        Point(corners[6] / photoWidth, corners[7] / photoHeight),
    )

    private fun isDark(pixel: Int) = Color.red(pixel) < 80 && Color.green(pixel) < 80 && Color.blue(pixel) < 80

    @Test
    fun a_tilted_page_comes_out_flat_with_its_own_shape() = runBlocking {
        val result = ops.warp(photograph(), quad, outWidthPx = 840)
        val flat = BitmapFactory.decodeByteArray(result.jpeg, 0, result.jpeg.size)

        // The shape: an A4 sheet is 210 / 297 = 0.707 wide for its height.
        val aspect = flat.width.toFloat() / flat.height
        assertEquals("aspect of the warped page", 0.707f, aspect, 0.05f)

        // The border sits on the outside on all four sides, so the picture is the page and nothing round it.
        val midX = flat.width / 2
        val midY = flat.height / 2
        assertTrue("top border", isDark(flat.getPixel(midX, flat.height / 40)))
        assertTrue("bottom border", isDark(flat.getPixel(midX, flat.height - 1 - flat.height / 40)))
        assertTrue("left border", isDark(flat.getPixel(flat.width / 40, midY)))
        assertTrue("right border", isDark(flat.getPixel(flat.width - 1 - flat.width / 40, midY)))

        // The cross runs corner to corner: dark near the centre, light a quarter of the way along the other diagonal.
        assertTrue("cross centre", isDark(flat.getPixel(midX, midY)))
        val offDiagonal = flat.getPixel(flat.width * 3 / 4, flat.height / 4)
        assertTrue("away from both lines", !isDark(offDiagonal))
    }

    @Test
    fun the_edges_of_the_warped_page_are_straight() = runBlocking {
        val result = ops.warp(photograph(), quad, outWidthPx = 840)
        val flat = BitmapFactory.decodeByteArray(result.jpeg, 0, result.jpeg.size)
        // On a straight page the left border is the same distance in from the left edge at every height. Measure where
        // the first dark pixel is on ten rows and require them to agree within a few pixels.
        val inset = (1 until 10).map { row ->
            val y = flat.height * row / 10
            (0 until flat.width / 4).firstOrNull { x -> isDark(flat.getPixel(x, y)) } ?: -1
        }.filter { it >= 0 }
        assertTrue("most rows find the border", inset.size >= 7)
        val drift = abs(inset.max() - inset.min())
        assertTrue("border drifts by $drift px", drift <= flat.width / 25)
    }

    @Test
    fun a_narrow_outline_is_drawn_smaller_in_the_same_shape_and_not_dozens_of_times_taller_than_wide() = runBlocking {
        // A strip a tenth of the picture wide and nearly all of it tall, asked for at the usual A4 width: unbounded, that is a
        // picture of 2480 x 18000 (45 million pixels) from one odd outline.
        val strip = Quad(Point(0.45f, 0.02f), Point(0.55f, 0.02f), Point(0.55f, 0.98f), Point(0.45f, 0.98f))
        val capped = AndroidImageOps(DefaultAppDispatchers(), maxWarpPixels = 4_000_000L)

        val result = capped.warp(photograph(), strip, outWidthPx = 2480)

        assertTrue("${result.widthPx} x ${result.heightPx}", result.widthPx.toLong() * result.heightPx <= 4_040_000L)
        assertTrue("it is still the tall thing it was", result.heightPx > result.widthPx * 4)
        val decoded = BitmapFactory.decodeByteArray(result.jpeg, 0, result.jpeg.size)
        assertEquals(result.widthPx, decoded.width)
        assertEquals(result.heightPx, decoded.height)
    }
}

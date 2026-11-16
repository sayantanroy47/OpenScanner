// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.common

import android.graphics.Bitmap
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * A captured JPEG says which way is up in its EXIF tag, and every reader has to agree (M1 1.3-04).
 *
 * The picture is 40 wide and 20 tall with a red left half, tagged "rotate 90". Turned clockwise a quarter,
 * it is 20 wide and 40 tall and the red half is on top. Real JPEG, real `BitmapFactory`, real `ExifInterface`:
 * the point of the test is that no part of the chain is replaced.
 */
@RunWith(AndroidJUnit4::class)
class UprightBitmapTest {
    /**
     * A 40 x 20 picture with a red left half and a blue right half. With [greenTop], its top five rows are green as well, so a
     * mirror shows up: a flip moves the red half, and the green band moves to the bottom when the picture is flipped vertically.
     */
    private fun taggedJpeg(orientation: Int, greenTop: Boolean = false): ByteArray {
        val bitmap = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)
        for (x in 0 until 40) {
            for (y in 0 until 20) {
                val colour = when {
                    greenTop && y < 5 -> Color.GREEN
                    x < 20 -> Color.RED
                    else -> Color.BLUE
                }
                bitmap.setPixel(x, y, colour)
            }
        }
        val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it) }.toByteArray()
        val cache = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        val file = File.createTempFile("tagged", ".jpg", cache)
        return try {
            file.writeBytes(bytes)
            ExifInterface(file.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                saveAttributes()
            }
            file.readBytes()
        } finally {
            file.delete()
        }
    }

    @Test
    fun a_quarter_turn_tag_swaps_the_size_and_puts_the_left_side_on_top() {
        val bitmap = UprightBitmap.decode(taggedJpeg(ExifInterface.ORIENTATION_ROTATE_90))
        assertNotNull(bitmap)
        bitmap!!
        assertEquals(20, bitmap.width)
        assertEquals(40, bitmap.height)
        val top = bitmap.getPixel(10, 5)
        val bottom = bitmap.getPixel(10, 35)
        assert(Color.red(top) > 200 && Color.blue(top) < 80) { "top should be red, was ${Integer.toHexString(top)}" }
        assert(Color.blue(bottom) > 200 && Color.red(bottom) < 80) { "bottom should be blue" }
    }

    @Test
    fun an_untagged_picture_is_left_alone() {
        val bitmap = UprightBitmap.decode(taggedJpeg(ExifInterface.ORIENTATION_NORMAL))!!
        assertEquals(40, bitmap.width)
        assertEquals(20, bitmap.height)
        assertEquals(0, UprightBitmap.rotationOf(taggedJpeg(ExifInterface.ORIENTATION_NORMAL)))
    }

    @Test
    fun the_long_edge_cap_is_respected_after_the_turn() {
        val bitmap = UprightBitmap.decode(taggedJpeg(ExifInterface.ORIENTATION_ROTATE_270), maxEdge = 40)!!
        assertEquals(20, bitmap.width)
        assertEquals(40, bitmap.height)
    }

    @Test
    fun the_cap_holds_when_the_sample_overshoots_and_the_picture_still_comes_back_upright() {
        // 40 x 20 raw, sampled down to 20 x 10 for a cap of 15, then scaled to 15 x 8 before the turn: the long edge is
        // the cap, and the red half is still on top.
        val bitmap = UprightBitmap.decode(taggedJpeg(ExifInterface.ORIENTATION_ROTATE_90), maxEdge = 15)!!
        assertEquals(15, bitmap.height)
        assert(bitmap.width <= 15) { "the short edge should be no longer than the cap, was ${bitmap.width}" }
        val top = bitmap.getPixel(bitmap.width / 2, 1)
        assert(Color.red(top) > 200 && Color.blue(top) < 80) { "top should be red, was ${Integer.toHexString(top)}" }
    }

    private fun isRed(pixel: Int) = Color.red(pixel) > 200 && Color.blue(pixel) < 80 && Color.green(pixel) < 80
    private fun isBlue(pixel: Int) = Color.blue(pixel) > 200 && Color.red(pixel) < 80 && Color.green(pixel) < 80
    private fun isGreen(pixel: Int) = Color.green(pixel) > 200 && Color.red(pixel) < 80 && Color.blue(pixel) < 80

    @Test
    fun a_horizontal_flip_tag_mirrors_the_picture_and_keeps_its_size() {
        // Raw: red bottom-left, blue bottom-right, green band on top. Mirrored left to right, red moves to the right.
        val bitmap = UprightBitmap.decode(taggedJpeg(ExifInterface.ORIENTATION_FLIP_HORIZONTAL, greenTop = true))!!
        assertEquals(40, bitmap.width)
        assertEquals(20, bitmap.height)
        assert(isRed(bitmap.getPixel(35, 15))) { "right side should be red after a horizontal flip" }
        assert(isBlue(bitmap.getPixel(5, 15))) { "left side should be blue after a horizontal flip" }
        assert(isGreen(bitmap.getPixel(20, 2))) { "the green band should stay on top" }
    }

    @Test
    fun a_vertical_flip_tag_mirrors_the_picture_top_to_bottom_and_keeps_its_size() {
        val bitmap = UprightBitmap.decode(taggedJpeg(ExifInterface.ORIENTATION_FLIP_VERTICAL, greenTop = true))!!
        assertEquals(40, bitmap.width)
        assertEquals(20, bitmap.height)
        assert(isRed(bitmap.getPixel(5, 2))) { "the red half should be on top after a vertical flip" }
        assert(isGreen(bitmap.getPixel(5, 17))) { "the green band should be at the bottom after a vertical flip" }
    }

    @Test
    fun a_transpose_tag_turns_a_quarter_and_mirrors_so_the_raw_point_x_y_lands_on_y_x() {
        // Transpose is (x, y) to (y, x): the 40 x 20 raw picture becomes 20 x 40, and its green band becomes the left edge.
        val bitmap = UprightBitmap.decode(taggedJpeg(ExifInterface.ORIENTATION_TRANSPOSE, greenTop = true))!!
        assertEquals(20, bitmap.width)
        assertEquals(40, bitmap.height)
        assert(isRed(bitmap.getPixel(10, 10))) { "raw (10, 10) should land on (10, 10) and be red" }
        assert(isBlue(bitmap.getPixel(10, 30))) { "raw (30, 10) should land on (10, 30) and be blue" }
        assert(isGreen(bitmap.getPixel(2, 20))) { "the green band should be on the left after a transpose" }
    }

    @Test
    fun a_transverse_tag_turns_a_quarter_and_mirrors_so_the_raw_point_x_y_lands_on_h_minus_y_w_minus_x() {
        // Transverse is (x, y) to (19 - y, 39 - x) for this 40 x 20 picture: the green band ends up on the right edge.
        val bitmap = UprightBitmap.decode(taggedJpeg(ExifInterface.ORIENTATION_TRANSVERSE, greenTop = true))!!
        assertEquals(20, bitmap.width)
        assertEquals(40, bitmap.height)
        assert(isRed(bitmap.getPixel(9, 29))) { "raw (10, 10) should land on (9, 29) and be red" }
        assert(isBlue(bitmap.getPixel(9, 9))) { "raw (30, 10) should land on (9, 9) and be blue" }
        assert(isGreen(bitmap.getPixel(17, 19))) { "the green band should be on the right after a transverse turn" }
    }

    @Test
    fun a_region_of_a_turned_picture_is_cut_from_the_upright_side() {
        // 40 x 20 raw, red left half, tagged "rotate 90": upright it is 20 x 40 with the red half on TOP.
        val cache = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        val file = File.createTempFile("region", ".jpg", cache)
        file.writeBytes(taggedJpeg(ExifInterface.ORIENTATION_ROTATE_90))
        UprightRegion.open(file.absolutePath)!!.use { region ->
            val top = region.decode(0f, 0f, 1f, 0.4f, targetPx = 20)!!
            val bottom = region.decode(0f, 0.6f, 1f, 1f, targetPx = 20)!!
            val a = top.getPixel(top.width / 2, top.height / 2)
            val b = bottom.getPixel(bottom.width / 2, bottom.height / 2)
            assert(Color.red(a) > 200 && Color.blue(a) < 80) { "the top of the upright picture should be red" }
            assert(Color.blue(b) > 200 && Color.red(b) < 80) { "the bottom of the upright picture should be blue" }
            // A tall thin strip stays tall: the region was turned with the picture, not left in raw orientation.
            assertEquals(true, top.height <= top.width)
        }
        file.delete()
    }

    @Test
    fun a_region_asked_for_at_no_pixels_still_decodes_instead_of_looping() {
        // A zero target once doubled the sample size until it overflowed to zero and the division threw (A14-003).
        val cache = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        val file = File.createTempFile("region0", ".jpg", cache)
        file.writeBytes(taggedJpeg(ExifInterface.ORIENTATION_NORMAL))
        UprightRegion.open(file.absolutePath)!!.use { region ->
            val whole = region.decode(0f, 0f, 1f, 1f, targetPx = 0)
            assert(whole != null && whole.width > 0) { "a zero target should decode the region at its smallest, not fail" }
        }
        file.delete()
    }
}

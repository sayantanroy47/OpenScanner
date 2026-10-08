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
    private fun taggedJpeg(orientation: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)
        for (x in 0 until 40) for (y in 0 until 20) bitmap.setPixel(x, y, if (x < 20) Color.RED else Color.BLUE)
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
}

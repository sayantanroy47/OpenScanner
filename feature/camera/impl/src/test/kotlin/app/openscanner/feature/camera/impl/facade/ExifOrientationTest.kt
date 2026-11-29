// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl.facade

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import androidx.core.graphics.createBitmap
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

/** A still the camera could not tag is still stored upright, or is reported as a failure, never as a sideways page (M1 1.3-04). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExifOrientationTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** A landscape picture, 40 wide and 20 high, as a JPEG with no orientation tag: the way the sensor wrote it. */
    private fun rawJpeg(): ByteArray {
        val bitmap = createBitmap(40, 20, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun dimensionsOf(jpeg: ByteArray): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options)
        return options.outWidth to options.outHeight
    }

    @Test
    fun a_tag_that_can_be_written_keeps_the_rotation_the_camera_reported() {
        val result = ExifOrientation.ensure(rawJpeg(), 90, folder.root)

        assertThat(result).isInstanceOf(Oriented.Tagged::class.java)
        assertThat(ExifOrientation.degreesOf((result as Oriented.Tagged).jpeg)).isEqualTo(90)
    }

    @Test
    fun a_tag_that_cannot_be_written_turns_the_pixels_and_reports_them_upright() {
        // A scratch folder that does not exist: the tag cannot be rewritten, so the pixels are turned instead.
        val missing = File(folder.root, "missing")

        val result = ExifOrientation.ensure(rawJpeg(), 90, missing)

        assertThat(result).isInstanceOf(Oriented.Turned::class.java)
        val turned = result as Oriented.Turned
        // A landscape picture turned a quarter turn is portrait: 20 wide and 40 high.
        assertThat(turned.width).isEqualTo(20)
        assertThat(turned.height).isEqualTo(40)
        assertThat(dimensionsOf(turned.jpeg)).isEqualTo(20 to 40)
        // The turned bytes carry no rotation of their own, because the pixels already are upright.
        assertThat(ExifOrientation.degreesOf(turned.jpeg)).isEqualTo(0)
    }

    @Test
    fun a_still_that_can_be_made_upright_neither_way_is_a_failure_and_not_a_sideways_still() {
        val missing = File(folder.root, "missing")

        assertThat(ExifOrientation.ensure(byteArrayOf(1, 2, 3), 90, missing)).isNull()
    }

    @Test
    fun a_crop_turns_with_its_picture_clockwise() {
        // A 4 x 2 raw picture with a 2 x 1 strip in its top left corner: after a quarter turn the strip is in the top right, 1 x 2 pixels.
        assertThat(ExifOrientation.turnRect(0, 0, 2, 1, 90, 4, 2).toList()).isEqualTo(listOf(1, 0, 2, 2))
        assertThat(ExifOrientation.turnRect(0, 0, 2, 1, 180, 4, 2).toList()).isEqualTo(listOf(2, 1, 4, 2))
        // Three quarter turns clockwise is one quarter turn anticlockwise: the strip goes to the bottom left.
        assertThat(ExifOrientation.turnRect(0, 0, 2, 1, 270, 4, 2).toList()).isEqualTo(listOf(0, 2, 1, 4))
        assertThat(ExifOrientation.turnRect(0, 0, 2, 1, 0, 4, 2).toList()).isEqualTo(listOf(0, 0, 2, 1))
    }
}

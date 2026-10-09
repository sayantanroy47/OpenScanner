// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.imaging.codec

import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.core.graphics.get
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.engine.imaging.ImportedImage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * One file per format the importer claims to read, through the platform's own decoders (M1 1.12-03).
 *
 * Every picture in the corpus is the same composition - red top-left, green top-right, blue bottom-left, white elsewhere -
 * so a pass means the picture decoded *the right way up*, not just that something came out. The corpus is written by
 * Pillow (`tools/import/make_fixtures.py`), which is not what decodes it here.
 */
@RunWith(AndroidJUnit4::class)
class ImageImporterDeviceTest {
    private val importer = AndroidImageImporter(DefaultAppDispatchers())

    private fun fixture(name: String): File {
        val target = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "import-$name")
        InstrumentationRegistry.getInstrumentation().context.assets.open("import/$name").use { input ->
            target.outputStream().use { input.copyTo(it) }
        }
        return target
    }

    private fun import(name: String, maxLongEdgePx: Int = 4000): ImportedImage? =
        runBlocking { importer.import(fixture(name), maxLongEdgePx) }

    private fun pixel(image: ImportedImage, x: Float, y: Float): Int {
        val bitmap = BitmapFactory.decodeByteArray(image.jpeg, 0, image.jpeg.size)
        assertNotNull("the result must be a JPEG that decodes", bitmap)
        return bitmap[(bitmap.width * x).toInt(), (bitmap.height * y).toInt()]
    }

    private fun near(expected: Int, actual: Int, tolerance: Int = 60): Boolean =
        abs(Color.red(expected) - Color.red(actual)) <= tolerance &&
            abs(Color.green(expected) - Color.green(actual)) <= tolerance &&
            abs(Color.blue(expected) - Color.blue(actual)) <= tolerance

    /** The composition, read from the middle of each of its four areas. */
    private fun assertComposition(name: String, image: ImportedImage?) {
        assertNotNull("$name did not import", image)
        image!!
        assertEquals("$name width", 80, image.widthPx)
        assertEquals("$name height", 60, image.heightPx)
        assertTrue("$name top-left is not red", near(Color.rgb(220, 30, 30), pixel(image, 0.25f, 0.25f)))
        assertTrue("$name top-right is not green", near(Color.rgb(30, 200, 60), pixel(image, 0.75f, 0.25f)))
        assertTrue("$name bottom-left is not blue", near(Color.rgb(30, 60, 220), pixel(image, 0.25f, 0.75f)))
        assertTrue("$name bottom-right is not white", near(Color.WHITE, pixel(image, 0.75f, 0.75f)))
    }

    @Test
    fun aJpegThatFitsIsKeptByteForByte() {
        val source = fixture("photo.jpg")

        val image = runBlocking { importer.import(source, 4000) }

        assertNotNull(image)
        assertTrue("the JPEG was encoded a second time", image!!.jpeg.contentEquals(source.readBytes()))
        assertComposition("photo.jpg", image)
    }

    @Test
    fun aPngComesInUpright() = assertComposition("photo.png", import("photo.png"))

    @Test
    fun aWebpComesInUpright() = assertComposition("photo.webp", import("photo.webp"))

    @Test
    fun aBmpComesInUpright() = assertComposition("photo.bmp", import("photo.bmp"))

    @Test
    fun aGifGivesItsFirstFrameAndNotTheBlackOne() = assertComposition("photo.gif", import("photo.gif"))

    @Test
    fun aHeicComesInUpright() = assertComposition("photo.heic", import("photo.heic"))

    @Test
    fun anAvifComesInUpright() = assertComposition("photo.avif", import("photo.avif"))

    @Test
    fun aJpegWithAnOrientationTagIsReportedAndKeptUpright() {
        val source = fixture("rotated.jpg")

        val image = runBlocking { importer.import(source, 4000) }

        // Stored as 60 x 80 with "turn 90 degrees": the page is 80 x 60, and that is the size it is reported at.
        assertNotNull(image)
        assertEquals(80, image!!.widthPx)
        assertEquals(60, image.heightPx)
        // The bytes are untouched, so a reader that honours EXIF (the pipeline's `UprightBitmap`) turns them upright.
        assertTrue(image.jpeg.contentEquals(source.readBytes()))
        val upright = app.openscanner.core.common.UprightBitmap.decode(image.jpeg)!!
        assertEquals(80, upright.width)
        assertTrue(near(Color.rgb(220, 30, 30), upright[upright.width / 4, upright.height / 4]))
    }

    @Test
    fun transparencyBecomesWhitePaperNotBlack() {
        val image = import("alpha.png")

        assertNotNull(image)
        // The transparent bottom-right of the composition is paper.
        assertTrue(near(Color.WHITE, pixel(image!!, 0.75f, 0.75f)))
        assertTrue(near(Color.rgb(220, 30, 30), pixel(image, 0.25f, 0.25f)))
    }

    @Test
    fun aPictureLargerThanTheCapIsScaledDownWhileItIsRead() {
        val image = import("large.jpg", maxLongEdgePx = 800)

        assertNotNull(image)
        assertEquals(800, maxOf(image!!.widthPx, image.heightPx))
        assertEquals(600, minOf(image.widthPx, image.heightPx))
        val decoded = BitmapFactory.decodeByteArray(image.jpeg, 0, image.jpeg.size)
        assertEquals(image.widthPx, decoded.width)
    }

    @Test
    fun somethingThatIsNotAPictureIsRefusedNotCrashedOn() {
        assertNull(import("broken.jpg"))
        assertNull(runBlocking { importer.import(File("/no/such/file"), 4000) })
        assertSame(null, runBlocking { importer.import(File.createTempFile("empty", ".jpg"), 4000) })
    }
}

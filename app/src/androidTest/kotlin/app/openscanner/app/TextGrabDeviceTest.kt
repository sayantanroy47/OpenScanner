// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.openscanner.feature.camera.contract.TextGrabOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Text grab's reader on the device (M1 1.15-01): a still the way the camera hands one over - big, stored sideways with an
 * EXIF turn - through the app's real recogniser, with nothing written to the library.
 *
 * The time is printed, not asserted: the plan's "copy in 2 seconds" is a phone measurement, and an emulator's speed says little
 * about a phone's (recorded in DEFERRALS section 8).
 */
@RunWith(AndroidJUnit4::class)
class TextGrabDeviceTest {
    @get:org.junit.Rule
    val clean = CleanLibraryRule()

    private val application: OpenScannerApplication
        get() = ApplicationProvider.getApplicationContext<android.app.Application>() as OpenScannerApplication

    private fun sidewaysJpeg(): ByteArray {
        val upright = createBitmap(2400, 1600)
        val canvas = Canvas(upright)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 150f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        canvas.drawText("Platform 4", 200f, 500f, paint)
        canvas.drawText("Exit to the street", 200f, 800f, paint)
        canvas.drawText("Open 9 to 5", 200f, 1100f, paint)
        // The sensor's raw picture is the upright one turned a quarter the wrong way; EXIF says to turn it back.
        val quarterBack = Matrix().apply { postRotate(-90f) }
        val raw = Bitmap.createBitmap(upright, 0, 0, upright.width, upright.height, quarterBack, true)
        val cache = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        val file = File.createTempFile("grab", ".jpg", cache)
        file.outputStream().use { raw.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        ExifInterface(file.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        return file.readBytes().also { file.delete() }
    }

    @Test
    fun aSidewaysStillIsReadUprightAndNothingIsKept() = runBlocking {
        val before = application.container.documentRepository.allDocumentIds().size
        val started = System.nanoTime()

        val outcome = application.container.textGrabber.read(sidewaysJpeg())

        println("TEXTGRAB read in ${(System.nanoTime() - started) / 1_000_000} ms: $outcome")
        val lines = (outcome as TextGrabOutcome.Lines).lines
        assertTrue("lines: $lines", lines.any { it.contains("Platform 4") })
        assertTrue("lines: $lines", lines.any { it.contains("Exit to the street") })
        assertTrue("lines: $lines", lines.any { it.contains("Open 9 to 5") })
        // No document, page or recognised-text record came out of it.
        assertTrue(application.container.documentRepository.allDocumentIds().size == before)
    }
}

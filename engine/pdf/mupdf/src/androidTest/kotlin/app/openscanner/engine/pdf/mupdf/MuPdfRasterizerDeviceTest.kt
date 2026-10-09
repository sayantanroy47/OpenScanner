// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.core.graphics.get
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.common.DefaultAppDispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * PDFs and TIFFs turned into pictures (M1 1.12-03, 1.12-04).
 *
 * The documents come from Pillow (`tools/import/make_fixtures.py`), so what is drawn is read by MuPDF from files MuPDF did not
 * write: a two-page PDF whose pages are 300 x 400 and 400 x 300 pixels at 100 dpi (216 x 288 and 288 x 216 points), and a
 * three-page TIFF of three different sizes. Each page is the same red / green / blue / white composition.
 */
@RunWith(AndroidJUnit4::class)
class MuPdfRasterizerDeviceTest {
    private val rasterizer = MuPdfRasterizer(DefaultAppDispatchers())

    private fun fixture(name: String): File {
        val target = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "doc-$name")
        InstrumentationRegistry.getInstrumentation().context.assets.open("import/$name").use { input ->
            target.outputStream().use { input.copyTo(it) }
        }
        return target
    }

    private fun near(expected: Int, actual: Int, tolerance: Int = 70): Boolean =
        abs(Color.red(expected) - Color.red(actual)) <= tolerance &&
            abs(Color.green(expected) - Color.green(actual)) <= tolerance &&
            abs(Color.blue(expected) - Color.blue(actual)) <= tolerance

    private fun assertComposition(label: String, jpeg: ByteArray) {
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertNotNull("$label is not a JPEG", bitmap)
        fun at(x: Float, y: Float) = bitmap[(bitmap.width * x).toInt(), (bitmap.height * y).toInt()]
        assertTrue("$label top-left is not red", near(Color.rgb(220, 30, 30), at(0.25f, 0.25f)))
        assertTrue("$label top-right is not green", near(Color.rgb(30, 200, 60), at(0.75f, 0.25f)))
        assertTrue("$label bottom-left is not blue", near(Color.rgb(30, 60, 220), at(0.25f, 0.75f)))
        assertTrue("$label bottom-right is not white", near(Color.WHITE, at(0.75f, 0.75f)))
    }

    @Test
    fun aPdfHasItsPagesAndEachIsDrawnAtTheAskedResolution() = runBlocking {
        val pdf = fixture("two-pages.pdf")

        assertEquals(2, rasterizer.pageCount(pdf))
        val first = rasterizer.render(pdf, 0, dpi = 300, maxLongEdgePx = 10_000)
        val second = rasterizer.render(pdf, 1, dpi = 300, maxLongEdgePx = 10_000)

        assertNotNull(first)
        assertNotNull(second)
        // 216 x 288 pt at 300 dpi is 900 x 1200 px; the second page is the other way round.
        assertEquals(900, first!!.widthPx)
        assertEquals(1200, first.heightPx)
        assertEquals(1200, second!!.widthPx)
        assertEquals(900, second.heightPx)
        assertComposition("pdf page 1", first.jpeg)
        assertComposition("pdf page 2", second.jpeg)
    }

    @Test
    fun theLongEdgeCapWinsOverTheResolution() = runBlocking {
        val page = rasterizer.render(fixture("two-pages.pdf"), 0, dpi = 300, maxLongEdgePx = 600)

        assertNotNull(page)
        assertEquals(600, maxOf(page!!.widthPx, page.heightPx))
        assertEquals(450, minOf(page.widthPx, page.heightPx))
        assertComposition("capped page", page.jpeg)
    }

    @Test
    fun aMultiPageTiffIsOnePagePerImage() = runBlocking {
        val tiff = fixture("three-pages.tiff")

        assertEquals(3, rasterizer.pageCount(tiff))
        val sizes = (0 until 3).map { index ->
            val page = rasterizer.render(tiff, index, dpi = 72, maxLongEdgePx = 10_000)
            assertNotNull("page $index", page)
            assertComposition("tiff page $index", page!!.jpeg)
            page.widthPx to page.heightPx
        }
        // 120 x 90, 60 x 90 and 90 x 120 pixels, in that order: each page is the picture it was, not a resize of the first.
        assertTrue("the three pages differ: $sizes", sizes.distinct().size == 3)
        assertTrue(sizes[0].first > sizes[0].second)
        assertTrue(sizes[2].second > sizes[2].first)
    }

    @Test
    fun aSinglePictureOpensAsOnePage() = runBlocking {
        val png = fixture("single.png")

        assertEquals(1, rasterizer.pageCount(png))
        assertNotNull(rasterizer.render(png, 0, dpi = 72, maxLongEdgePx = 4000))
    }

    @Test
    fun aFileThatIsNotADocumentHasNoPagesAndNoPictures() = runBlocking {
        val broken = fixture("broken.pdf")

        assertEquals(0, rasterizer.pageCount(broken))
        assertNull(rasterizer.render(broken, 0, dpi = 300, maxLongEdgePx = 4000))
        assertEquals(0, rasterizer.pageCount(File("/no/such/file.pdf")))
    }

    @Test
    fun aPageThatDoesNotExistIsNull() = runBlocking {
        assertNull(rasterizer.render(fixture("two-pages.pdf"), 9, dpi = 300, maxLongEdgePx = 4000))
    }
}

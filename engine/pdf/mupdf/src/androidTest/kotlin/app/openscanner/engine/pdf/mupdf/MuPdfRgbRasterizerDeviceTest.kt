// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.engine.pdf.RgbPage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/**
 * The archival export's source pixels (FR-CNV-013): a PDF page drawn as raw RGB, with nothing lossy in between.
 *
 * The fixture is the two-page PDF from `tools/import/make_fixtures.py`, whose pages are 216 x 288 and 288 x 216 points, each a red,
 * green, blue and white composition. Runs on the emulator only; the host lane does not start MuPDF.
 */
@RunWith(AndroidJUnit4::class)
class MuPdfRgbRasterizerDeviceTest {
    private val rasterizer = MuPdfRasterizer(DefaultAppDispatchers())

    private fun fixture(name: String): File {
        val target = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "archival-$name")
        InstrumentationRegistry.getInstrumentation().context.assets.open("import/$name").use { input ->
            target.outputStream().use { input.copyTo(it) }
        }
        return target
    }

    /** The colour of the pixel at fraction ([x], [y]) of the page, as red, green and blue. */
    private fun RgbPage.at(x: Float, y: Float): Triple<Int, Int, Int> {
        val column = (width * x).toInt()
        val row = (height * y).toInt()
        val at = (row * width + column) * RgbPage.CHANNELS
        return Triple(rgb[at].toInt() and 0xFF, rgb[at + 1].toInt() and 0xFF, rgb[at + 2].toInt() and 0xFF)
    }

    private fun assertNear(label: String, expected: Triple<Int, Int, Int>, actual: Triple<Int, Int, Int>) {
        val tolerance = 70
        assertTrue(
            "$label was $actual, expected about $expected",
            abs(expected.first - actual.first) <= tolerance &&
                abs(expected.second - actual.second) <= tolerance &&
                abs(expected.third - actual.third) <= tolerance,
        )
    }

    @Test
    fun a_page_is_drawn_as_raw_rgb_at_the_asked_resolution() = runBlocking {
        val pdf = fixture("two-pages.pdf")

        val page = rasterizer.renderRgb(pdf, 0, dpi = 300, maxLongEdgePx = 0)

        assertNotNull(page)
        // 216 x 288 pt at 300 dpi is 900 x 1200 px, and the RGB bytes are exactly three to a pixel.
        assertEquals(900, page!!.width)
        assertEquals(1200, page.height)
        assertEquals(900 * 1200 * RgbPage.CHANNELS, page.rgb.size)
    }

    @Test
    fun the_colours_of_the_page_come_back_as_drawn() = runBlocking {
        val page = rasterizer.renderRgb(fixture("two-pages.pdf"), 0, dpi = 300, maxLongEdgePx = 0)!!

        assertNear("top-left", Triple(220, 30, 30), page.at(0.25f, 0.25f))
        assertNear("top-right", Triple(30, 200, 60), page.at(0.75f, 0.25f))
        assertNear("bottom-left", Triple(30, 60, 220), page.at(0.25f, 0.75f))
        assertNear("bottom-right", Triple(255, 255, 255), page.at(0.75f, 0.75f))
    }

    @Test
    fun the_long_edge_cap_is_applied_when_one_is_given() = runBlocking {
        val page = rasterizer.renderRgb(fixture("two-pages.pdf"), 0, dpi = 300, maxLongEdgePx = 600)!!

        assertEquals(600, maxOf(page.width, page.height))
        assertEquals(450, minOf(page.width, page.height))
        assertEquals(page.width * page.height * RgbPage.CHANNELS, page.rgb.size)
    }

    @Test
    fun a_page_that_does_not_exist_is_not_drawn() = runBlocking {
        assertEquals(null, rasterizer.renderRgb(fixture("two-pages.pdf"), 9, dpi = 300, maxLongEdgePx = 0))
    }
}

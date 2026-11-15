// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.PdfComposer
import app.openscanner.engine.pdf.PdfImageExtraction
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Removing images on the device (phase 5.1, FR-PDF-017). **Written, not run**: it needs the native `os_pdf` library and an emulator or a
 * phone. Each check reads the result back through [MuPdfComposer.extractImages], which is MuPDF's own parser, so the removal is judged
 * by what the file still contains.
 */
@RunWith(AndroidJUnit4::class)
class MuPdfRemoveImagesDeviceTest {
    private val dispatchers = TestDispatchers(eager = true)
    private val exporter = MuPdfExporter(dispatchers)
    private val composer: PdfComposer = MuPdfComposer(dispatchers)
    private lateinit var folder: File
    private lateinit var grey: ByteArray

    @Before
    fun setUp() {
        val cache = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        folder = File(cache, "remove-images-${System.nanoTime()}")
        folder.mkdirs()
        grey = InstrumentationRegistry.getInstrumentation().context.assets.open("gray64.jpg").use { it.readBytes() }
    }

    private suspend fun scanPdf(name: String, pages: Int): File {
        val target = File(folder, name)
        val page = PdfPageImage.Jpeg(bytes = grey, widthPx = 64, heightPx = 64, widthPt = 612f, heightPt = 792f, components = 1)
        assertIs<PdfWriteResult.Written>(exporter.write(target.absolutePath, title = name, pages = List(pages) { page }))
        return target
    }

    private suspend fun imagesOn(file: File, pages: List<Int>): Int {
        val result = composer.extractImages(file.absolutePath, null, pages) { }
        return (result as PdfImageExtraction.Extracted).count
    }

    @Test
    fun removing_the_images_of_one_page_leaves_the_other_pages_images_in_place() = runTest {
        val source = scanPdf("two-pages.pdf", pages = 2)
        assertEquals(2, imagesOn(source, listOf(0, 1)))
        val out = File(folder, "without-page-one.pdf")

        val result = composer.removeImages(source.absolutePath, null, listOf(0), out.absolutePath, "without")

        assertIs<PdfWriteResult.Written>(result)
        assertEquals(0, imagesOn(out, listOf(0)))
        assertEquals(1, imagesOn(out, listOf(1)))
    }

    @Test
    fun removing_images_keeps_the_page_count_and_the_other_pages_bytes_readable() = runTest {
        val source = scanPdf("kept.pdf", pages = 3)
        val out = File(folder, "kept-out.pdf")

        assertIs<PdfWriteResult.Written>(composer.removeImages(source.absolutePath, null, listOf(1), out.absolutePath, "kept"))

        assertEquals(1, imagesOn(out, listOf(0)))
        assertEquals(0, imagesOn(out, listOf(1)))
        assertEquals(1, imagesOn(out, listOf(2)))
    }

    @Test
    fun a_single_image_page_is_written_with_no_image_left() = runTest {
        val source = scanPdf("plain.pdf", pages = 1)
        val out = File(folder, "plain-out.pdf")

        assertIs<PdfWriteResult.Written>(composer.removeImages(source.absolutePath, null, listOf(0), out.absolutePath, "plain"))

        assertEquals(0, imagesOn(out, listOf(0)))
    }
}

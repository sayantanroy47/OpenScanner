// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.ComposedPage
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfComposer
import app.openscanner.engine.pdf.PdfComposition
import app.openscanner.engine.pdf.PdfCompositionSource
import app.openscanner.engine.pdf.PdfCropRegion
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfImageExtraction
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfPiece
import app.openscanner.engine.pdf.PdfSource
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The workbench's composer and image reader on the device (phase 5.1). **Written, not run**: they need the native `os_pdf` library
 * and an emulator or a phone. They are the acceptance checks for FR-PDF-017 (a JPEG stream comes back byte for byte, both when the
 * writer embedded it and when a composed page drew it) and for the crop the writer stores.
 *
 * Every read-back goes through [MuPdfEditor.inspect] or [MuPdfComposer.extractImages], which are MuPDF's own parser, so the checks
 * do not trust what the writer says it wrote.
 */
@RunWith(AndroidJUnit4::class)
class MuPdfComposerDeviceTest {
    private val dispatchers = TestDispatchers(eager = true)
    private val exporter = MuPdfExporter(dispatchers)
    private val editor: PdfEditor = MuPdfEditor(dispatchers)
    private val composer: PdfComposer = MuPdfComposer(dispatchers)
    private lateinit var folder: File
    private lateinit var grey: ByteArray

    @Before
    fun setUp() {
        val cache = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        folder = File(cache, "composer-${System.nanoTime()}")
        folder.mkdirs()
        grey = InstrumentationRegistry.getInstrumentation().context.assets.open("gray64.jpg").use { it.readBytes() }
    }

    /** A PDF of [pages] scan pages carrying the known JPEG, written by the same writer the app uses for scans. */
    private suspend fun scanPdf(name: String, pages: Int): File {
        val target = File(folder, name)
        val page = PdfPageImage.Jpeg(bytes = grey, widthPx = 64, heightPx = 64, widthPt = 612f, heightPt = 792f, components = 1)
        val result = exporter.write(target.absolutePath, title = name, pages = List(pages) { page })
        assertIs<PdfWriteResult.Written>(result)
        return target
    }

    @Test
    fun a_jpeg_stream_written_into_a_pdf_comes_back_byte_for_byte() = runTest {
        val file = scanPdf("scan.pdf", pages = 1)

        val images = mutableListOf<ByteArray>()
        val filters = mutableListOf<String>()
        val result = composer.extractImages(file.absolutePath, null, listOf(0)) { image ->
            images += image.bytes
            filters += image.filter
        }

        assertEquals(PdfImageExtraction.Extracted(1), result)
        assertEquals(listOf("DCTDecode"), filters)
        assertContentEquals(grey, images.single())
    }

    @Test
    fun a_jpeg_drawn_by_a_composed_page_extracts_byte_for_byte() = runTest {
        val target = File(folder, "composed.pdf")
        val composition = PdfComposition(
            destination = target.absolutePath,
            title = "composed",
            sources = emptyList<PdfCompositionSource>(),
            pieces = listOf(PdfPiece.Jpeg(bytes = grey, widthPx = 64, heightPx = 64, components = 1)),
            pages = listOf(
                ComposedPage(
                    widthPt = 612f,
                    heightPt = 792f,
                    content = "q 612 0 0 792 0 0 cm /OsX0 Do Q".toByteArray(Charsets.US_ASCII),
                    pieces = listOf(0),
                ),
            ),
        )

        assertIs<PdfWriteResult.Written>(composer.compose(composition))

        val images = mutableListOf<ByteArray>()
        composer.extractImages(target.absolutePath, null, listOf(0)) { images += it.bytes }
        assertEquals(1, images.size)
        assertContentEquals(grey, images.single())
    }

    @Test
    fun a_composed_page_keeps_its_size_and_is_read_back_at_it() = runTest {
        val target = File(folder, "sized.pdf")
        val composition = PdfComposition(
            destination = target.absolutePath,
            title = "sized",
            sources = emptyList(),
            pieces = emptyList(),
            pages = listOf(ComposedPage(widthPt = 300f, heightPt = 400f, content = "BT ET".toByteArray(), pieces = emptyList())),
        )

        assertIs<PdfWriteResult.Written>(composer.compose(composition))

        val opened = editor.inspect(target.absolutePath, password = null)
        assertIs<PdfOpenResult.Opened>(opened)
        assertEquals(300f, opened.info.pages.single().widthPt, 0.5f)
        assertEquals(400f, opened.info.pages.single().heightPt, 0.5f)
    }

    @Test
    fun a_composed_page_that_draws_another_file_page_is_the_same_size_as_that_page() = runTest {
        val source = scanPdf("source.pdf", pages = 1)
        val target = File(folder, "overlaid.pdf")
        val composition = PdfComposition(
            destination = target.absolutePath,
            title = "overlaid",
            sources = listOf(PdfCompositionSource(source.absolutePath, null)),
            pieces = listOf(PdfPiece.SourcePage(source = 0, page = 0)),
            pages = listOf(
                ComposedPage(
                    widthPt = 612f,
                    heightPt = 792f,
                    content = "q 1 0 0 1 0 0 cm /OsX0 Do Q".toByteArray(Charsets.US_ASCII),
                    pieces = listOf(0),
                ),
            ),
        )

        assertIs<PdfWriteResult.Written>(composer.compose(composition))

        val opened = editor.inspect(target.absolutePath, password = null)
        assertIs<PdfOpenResult.Opened>(opened)
        assertEquals(612f, opened.info.pages.single().widthPt, 0.5f)
    }

    @Test
    fun a_crop_is_stored_so_the_page_is_read_back_at_the_cropped_size() = runTest {
        val source = scanPdf("cropped-source.pdf", pages = 1)
        val target = File(folder, "cropped.pdf")
        val assembly = PdfAssembly(
            destination = target.absolutePath,
            title = "cropped",
            sources = listOf(
                PdfSource(
                    path = source.absolutePath,
                    password = null,
                    pages = listOf(PdfSourcePage(index = 0, rotation = 0, crop = PdfCropRegion(0f, 0f, 300f, 792f))),
                ),
            ),
        )

        assertIs<PdfWriteResult.Written>(editor.assemble(assembly))

        val opened = editor.inspect(target.absolutePath, password = null)
        assertIs<PdfOpenResult.Opened>(opened)
        assertEquals(300f, opened.info.pages.single().widthPt, 0.5f)
        assertTrue(opened.info.pages.single().heightPt > 700f)
    }

    @Test
    fun a_rotated_page_is_cropped_in_the_frame_it_shows() = runTest {
        val source = scanPdf("rotated-source.pdf", pages = 1)
        val target = File(folder, "rotated-cropped.pdf")
        // Shown turned a quarter, the page is 792 wide and 612 high; the crop keeps its left 200 points.
        val assembly = PdfAssembly(
            destination = target.absolutePath,
            title = "rotated",
            sources = listOf(
                PdfSource(
                    path = source.absolutePath,
                    password = null,
                    pages = listOf(PdfSourcePage(index = 0, rotation = 90, crop = PdfCropRegion(0f, 0f, 200f, 612f))),
                ),
            ),
        )

        assertIs<PdfWriteResult.Written>(editor.assemble(assembly))

        val opened = editor.inspect(target.absolutePath, password = null)
        assertIs<PdfOpenResult.Opened>(opened)
        assertEquals(200f, opened.info.pages.single().widthPt, 0.5f)
        assertEquals(612f, opened.info.pages.single().heightPt, 0.5f)
        assertEquals(90, opened.info.pages.single().rotation)
    }
}

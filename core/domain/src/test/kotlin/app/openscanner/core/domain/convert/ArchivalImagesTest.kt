// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import app.openscanner.core.domain.export.PageRange
import app.openscanner.core.testing.FakeImageOps
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.RasterizedPage
import app.openscanner.engine.pdf.RgbPage
import app.openscanner.engine.pdf.RgbPageRasterizer
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

/**
 * The archival exports (FR-CNV-013): one lossless PNG per page, and one multi-page TIFF. The page renderers are fakes that return
 * known pixels, so a PNG that decodes to the same colours proves the export is lossless.
 *
 * Runs under Robolectric with the native graphics. Not run in this environment; the orchestrator's host lane runs it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArchivalImagesTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val dispatchers = TestDispatchers(eager = true)
    private val source = File("unused.pdf")

    /** A document of [pages] pages, each [WIDTH] by [HEIGHT] of one colour that depends on the page number. */
    private class FakePictures(
        private val pages: Int,
        private val failingPages: Set<Int> = emptySet(),
    ) : RgbPageRasterizer {
        val renderRequests = mutableListOf<Int>()
        val dpis = mutableListOf<Int>()
        val longEdgeCaps = mutableListOf<Int>()

        override suspend fun pageCount(file: File): Int = pages

        override suspend fun renderRgb(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RgbPage? {
            renderRequests += index
            dpis += dpi
            longEdgeCaps += maxLongEdgePx
            if (index in failingPages) return null
            return RgbPage(WIDTH, HEIGHT, colourOf(index))
        }
    }

    private inner class FakeScans(private val refusal: PdfOpenFailure? = null) : DocumentRasterizer {
        override suspend fun pageCount(file: File): Int = 0

        override suspend fun openFailure(file: File): PdfOpenFailure? = refusal

        override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage =
            RasterizedPage(jpegPage(), WIDTH, HEIGHT)
    }

    /** Keeps every file it is asked for, in memory, by name. */
    private class MemorySink(private val refuse: Boolean = false) : PictureSink {
        val files = LinkedHashMap<String, ByteArrayOutputStream>()
        val mimeTypes = mutableListOf<String>()

        override fun create(name: String, mimeType: String): OutputStream? {
            if (refuse) return null
            mimeTypes += mimeType
            return ByteArrayOutputStream().also { files[name] = it }
        }
    }

    /** A stream that records whether it was closed, which is how the TIFF export tells the provider it is complete. */
    private class ClosingStream : ByteArrayOutputStream() {
        var closed = false

        override fun close() {
            closed = true
            super.close()
        }
    }

    private fun jpegPage(): ByteArray {
        val bitmap = createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.GREEN)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    /** Runs [block] and returns the exception of [type] it throws; fails the test when it throws nothing or something else. */
    private suspend fun <T : Throwable> refusal(type: Class<T>, block: suspend () -> Unit): T {
        try {
            block()
        } catch (thrown: Throwable) {
            if (type.isInstance(thrown)) {
                @Suppress("UNCHECKED_CAST")
                return thrown as T
            }
            throw thrown
        }
        throw AssertionError("expected ${type.simpleName}, but nothing was thrown")
    }

    private fun exporter(
        pictures: RgbPageRasterizer,
        ops: FakeImageOps = FakeImageOps(),
        scans: DocumentRasterizer = FakeScans(),
    ) = ArchivalImages(
        pictures = pictures,
        scans = scans,
        binariser = ops,
        workspace = ConversionWorkspace(temp.newFolder("conversions")),
        dispatchers = dispatchers,
    )

    @Test
    fun every_page_becomes_one_lossless_png_numbered_from_one() = runTest {
        val sink = MemorySink()

        val written = exporter(FakePictures(pages = 3)).exportPngFiles(
            source,
            "Report",
            ArchivalOptions(format = ArchivalFormat.PNG),
            sink,
        )

        assertThat(written).isEqualTo(3)
        assertThat(sink.files.keys).containsExactly("Report_0001.png", "Report_0002.png", "Report_0003.png").inOrder()
        assertThat(sink.mimeTypes.distinct()).containsExactly("image/png")
    }

    @Test
    fun the_png_decodes_to_the_same_colours_as_the_page() = runTest {
        val sink = MemorySink()
        exporter(FakePictures(pages = 2)).exportPngFiles(source, "Report", ArchivalOptions(format = ArchivalFormat.PNG), sink)

        for (page in 0 until 2) {
            val bytes = sink.files.getValue("Report_000${page + 1}.png").toByteArray()
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            assertThat(decoded.width).isEqualTo(WIDTH)
            assertThat(decoded.height).isEqualTo(HEIGHT)
            val expected = colourOf(page)
            for (y in 0 until HEIGHT) {
                for (x in 0 until WIDTH) {
                    val at = (y * WIDTH + x) * RgbPage.CHANNELS
                    val pixel = decoded[x, y]
                    assertThat(Color.red(pixel)).isEqualTo(expected[at].toInt() and 0xFF)
                    assertThat(Color.green(pixel)).isEqualTo(expected[at + 1].toInt() and 0xFF)
                    assertThat(Color.blue(pixel)).isEqualTo(expected[at + 2].toInt() and 0xFF)
                }
            }
            decoded.recycle()
        }
    }

    @Test
    fun the_selected_dpi_is_the_one_the_renderer_is_asked_for() = runTest {
        val pictures = FakePictures(pages = 1)
        exporter(pictures).exportPngFiles(source, "Scan", ArchivalOptions(format = ArchivalFormat.PNG, dpi = 200), MemorySink())

        assertThat(pictures.dpis).containsExactly(200)
    }

    @Test
    fun a_page_range_saves_only_the_pages_it_names() = runTest {
        val pictures = FakePictures(pages = 5)
        val sink = MemorySink()

        val written = exporter(pictures).exportPngFiles(
            source,
            "Scan",
            ArchivalOptions(format = ArchivalFormat.PNG, pages = PageRange.Span(2, 3)),
            sink,
        )

        assertThat(written).isEqualTo(2)
        assertThat(pictures.renderRequests).containsExactly(1, 2).inOrder()
        assertThat(sink.files.keys).containsExactly("Scan_0002.png", "Scan_0003.png").inOrder()
    }

    @Test
    fun progress_is_reported_once_per_page() = runTest {
        val progress = mutableListOf<Pair<Int, Int>>()

        exporter(FakePictures(pages = 3)).exportPngFiles(
            source,
            "Scan",
            ArchivalOptions(format = ArchivalFormat.PNG),
            MemorySink(),
        ) { done, total -> progress += done to total }

        assertThat(progress).containsExactly(1 to 3, 2 to 3, 3 to 3).inOrder()
    }

    @Test
    fun a_file_that_reports_no_pages_is_refused_before_anything_is_written() = runTest {
        val sink = MemorySink()
        val refused = refusal(ConversionException::class.java) {
            exporter(FakePictures(pages = 0)).exportPngFiles(source, "Scan", ArchivalOptions(format = ArchivalFormat.PNG), sink)
        }
        assertThat(refused.failure).isEqualTo(ConversionFailure.UNREADABLE_FILE)
        assertThat(sink.files).isEmpty()
    }

    @Test
    fun a_password_protected_file_is_a_PASSWORD_PROTECTED_failure() = runTest {
        val sink = MemorySink()
        val refused = refusal(ConversionException::class.java) {
            exporter(FakePictures(pages = 0), scans = FakeScans(PdfOpenFailure.PASSWORD_REQUIRED))
                .exportPngFiles(source, "Scan", ArchivalOptions(format = ArchivalFormat.PNG), sink)
        }
        assertThat(refused.failure).isEqualTo(ConversionFailure.PASSWORD_PROTECTED)
        assertThat(sink.files).isEmpty()
    }

    @Test
    fun a_page_that_cannot_be_drawn_fails_the_export() = runTest {
        val refused = refusal(ConversionException::class.java) {
            exporter(FakePictures(pages = 2, failingPages = setOf(1)))
                .exportPngFiles(source, "Scan", ArchivalOptions(format = ArchivalFormat.PNG), MemorySink())
        }
        assertThat(refused.failure).isEqualTo(ConversionFailure.RENDER_FAILED)
    }

    @Test
    fun a_sink_that_refuses_a_file_fails_the_export_with_a_write_failure() = runTest {
        val refused = refusal(ConversionException::class.java) {
            exporter(FakePictures(pages = 1))
                .exportPngFiles(source, "Scan", ArchivalOptions(format = ArchivalFormat.PNG), MemorySink(refuse = true))
        }
        assertThat(refused.failure).isEqualTo(ConversionFailure.WRITE_FAILED)
    }

    @Test
    fun a_tiff_export_starts_with_the_tiff_header_and_closes_its_stream_when_done() = runTest {
        val output = ClosingStream()

        val pictures = FakePictures(pages = 3)
        val pages = exporter(pictures).exportTiff(
            source,
            ArchivalOptions(format = ArchivalFormat.TIFF_LZW),
            output,
        )

        assertThat(pages).isEqualTo(3)
        // A colour page is capped on its long side, so no page asks the renderer for an unbounded bitmap.
        assertThat(pictures.longEdgeCaps).containsExactly(
            ArchivalImages.COLOUR_LONG_EDGE_PX,
            ArchivalImages.COLOUR_LONG_EDGE_PX,
            ArchivalImages.COLOUR_LONG_EDGE_PX,
        ).inOrder()
        assertThat(output.closed).isTrue()
        val bytes = output.toByteArray()
        assertThat(bytes.take(4)).containsExactly('I'.code.toByte(), 'I'.code.toByte(), 42.toByte(), 0.toByte()).inOrder()
    }

    @Test
    fun a_black_and_white_tiff_binarises_each_page_with_the_imaging_engine() = runTest {
        val ops = FakeImageOps()
        val output = ClosingStream()

        val pages = exporter(FakePictures(pages = 2), ops).exportTiff(
            source,
            ArchivalOptions(format = ArchivalFormat.TIFF_G4),
            output,
        )

        assertThat(pages).isEqualTo(2)
        assertThat(ops.bilevels).hasSize(2)
        assertThat(output.closed).isTrue()
    }

    @Test
    fun a_black_and_white_tiff_thresholds_each_page_from_its_rgb_and_not_from_a_jpeg_of_it() = runTest {
        val ops = FakeImageOps()
        val pictures = FakePictures(pages = 2)

        exporter(pictures, ops).exportTiff(source, ArchivalOptions(format = ArchivalFormat.TIFF_G4), ClosingStream())

        // The page is drawn to RGB at the colour cap, and the engine thresholds those pixels: no JPEG is made on the way.
        assertThat(pictures.longEdgeCaps).containsExactly(ArchivalImages.COLOUR_LONG_EDGE_PX, ArchivalImages.COLOUR_LONG_EDGE_PX)
        assertThat(ops.pixelBilevels).containsExactly(WIDTH to HEIGHT, WIDTH to HEIGHT).inOrder()
        assertThat(ops.bilevels).containsExactly(maxOf(WIDTH, HEIGHT), maxOf(WIDTH, HEIGHT)).inOrder()
    }

    @Test
    fun the_temporary_tiff_is_removed_once_it_has_been_copied_out() = runTest {
        val workspace = ConversionWorkspace(temp.newFolder("tiff-workspace"))
        val archive = ArchivalImages(FakePictures(pages = 1), FakeScans(), FakeImageOps(), workspace, dispatchers)

        archive.exportTiff(source, ArchivalOptions(format = ArchivalFormat.TIFF_LZW), ClosingStream())

        assertThat(workspace.root.listFiles()?.toList().orEmpty()).isEmpty()
    }

    @Test
    fun png_is_refused_by_the_tiff_export_and_tiff_by_the_png_export() = runTest {
        val archive = exporter(FakePictures(pages = 1))
        refusal(IllegalArgumentException::class.java) {
            archive.exportTiff(source, ArchivalOptions(format = ArchivalFormat.PNG), ClosingStream())
        }
        refusal(IllegalArgumentException::class.java) {
            archive.exportPngFiles(source, "Scan", ArchivalOptions(format = ArchivalFormat.TIFF_LZW), MemorySink())
        }
    }

    @Test
    fun the_default_options_are_a_png_at_300_dpi_for_every_page() {
        val options = ArchivalOptions()
        assertThat(options.format).isEqualTo(ArchivalFormat.PNG)
        assertThat(options.dpi).isEqualTo(300)
        assertThat(options.pages).isEqualTo(PageRange.All)
        assertThat(ArchivalOptions.DPI_CHOICES).containsExactly(200, 300).inOrder()
    }

    private companion object {
        const val WIDTH = 4
        const val HEIGHT = 3

        /** A colour that depends on the page, so a page mixed up with another would show. */
        fun colourOf(page: Int): ByteArray {
            val bytes = ByteArray(WIDTH * HEIGHT * RgbPage.CHANNELS)
            for (index in 0 until WIDTH * HEIGHT) {
                bytes[index * 3] = (40 * (page + 1) + index).toByte()
                bytes[index * 3 + 1] = (90 + index * 7).toByte()
                bytes[index * 3 + 2] = (200 - page * 50).toByte()
            }
            return bytes
        }
    }
}

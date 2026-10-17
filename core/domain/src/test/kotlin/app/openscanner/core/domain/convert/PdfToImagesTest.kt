// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import app.openscanner.core.domain.export.PageRange
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.RasterizedPage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertThrows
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
import java.util.zip.ZipInputStream

/**
 * PDF pages to pictures (FR-CNV-002): formats, DPI and quality, page ranges, one file per page or one ZIP, and the
 * failures. The renderer is a fake that returns real JPEG pages, so the encoders run for real.
 *
 * Runs under Robolectric with the native graphics. Not run in this environment; the orchestrator's host lane runs it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PdfToImagesTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val dispatchers = TestDispatchers(eager = true)
    private val source = File("unused.pdf")

    /** A document of [pages] pages whose renders are [render], or a real JPEG page when [render] is null. */
    private class FakeRasterizer(
        private val pages: Int,
        private val failingPages: Set<Int> = emptySet(),
        private val page: ByteArray,
    ) : DocumentRasterizer {
        val renderRequests = mutableListOf<Int>()
        var lastDpi: Int? = null

        override suspend fun pageCount(file: File): Int = pages

        override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? {
            renderRequests += index
            lastDpi = dpi
            if (index in failingPages) return null
            return RasterizedPage(page, 100, 80)
        }
    }

    /** Keeps every file it is asked for, in memory, by name. */
    private class MemorySink : PictureSink {
        val files = LinkedHashMap<String, ByteArrayOutputStream>()
        val mimeTypes = mutableListOf<String>()

        override fun create(name: String, mimeType: String): OutputStream? {
            mimeTypes += mimeType
            return ByteArrayOutputStream().also { files[name] = it }
        }
    }

    private fun jpegPage(): ByteArray {
        val bitmap = createBitmap(100, 80, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.GREEN)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun converter(rasterizer: DocumentRasterizer) = PdfToImages(rasterizer, dispatchers)

    @Test
    fun `every page becomes one JPG file, numbered from one`() = runTest {
        val rasterizer = FakeRasterizer(pages = 3, page = jpegPage())
        val sink = MemorySink()

        val written = converter(rasterizer).exportFiles(source, "Report", PdfToImagesOptions(), sink)

        assertThat(written).isEqualTo(3)
        assertThat(sink.files.keys).containsExactly("Report_001.jpg", "Report_002.jpg", "Report_003.jpg").inOrder()
        assertThat(sink.mimeTypes.distinct()).containsExactly("image/jpeg")
        val first = sink.files.getValue("Report_001.jpg").toByteArray()
        assertThat(first.take(2)).containsExactly(0xFF.toByte(), 0xD8.toByte()).inOrder()
    }

    @Test
    fun `PNG pages carry the PNG signature and the png extension`() = runTest {
        val sink = MemorySink()

        converter(FakeRasterizer(pages = 1, page = jpegPage())).exportFiles(
            source,
            "Scan",
            PdfToImagesOptions(format = PictureFormat.PNG),
            sink,
        )

        assertThat(sink.files.keys).containsExactly("Scan_001.png")
        assertThat(sink.mimeTypes).containsExactly("image/png")
        val bytes = sink.files.getValue("Scan_001.png").toByteArray()
        assertThat(bytes.take(4)).containsExactly(
            0x89.toByte(),
            0x50.toByte(),
            0x4E.toByte(),
            0x47.toByte(),
        ).inOrder()
    }

    @Test
    fun `WebP pages carry the RIFF container and the webp extension`() = runTest {
        val sink = MemorySink()

        converter(FakeRasterizer(pages = 1, page = jpegPage())).exportFiles(
            source,
            "Scan",
            PdfToImagesOptions(format = PictureFormat.WEBP),
            sink,
        )

        assertThat(sink.files.keys).containsExactly("Scan_001.webp")
        assertThat(sink.mimeTypes).containsExactly("image/webp")
        val bytes = sink.files.getValue("Scan_001.webp").toByteArray()
        assertThat(String(bytes.take(4).toByteArray(), Charsets.US_ASCII)).isEqualTo("RIFF")
    }

    @Test
    fun `a page range renders only the pages it names`() = runTest {
        val rasterizer = FakeRasterizer(pages = 5, page = jpegPage())
        val sink = MemorySink()

        converter(rasterizer).exportFiles(
            source,
            "Range",
            PdfToImagesOptions(pages = PageRange.parse("2-3")),
            sink,
        )

        assertThat(rasterizer.renderRequests).containsExactly(1, 2).inOrder()
        assertThat(sink.files.keys).containsExactly("Range_002.jpg", "Range_003.jpg").inOrder()
    }

    @Test
    fun `the chosen resolution reaches the renderer`() = runTest {
        val rasterizer = FakeRasterizer(pages = 1, page = jpegPage())

        converter(rasterizer).exportFiles(
            source,
            "Dpi",
            PdfToImagesOptions(dpi = 300),
            MemorySink(),
        )

        assertThat(rasterizer.lastDpi).isEqualTo(300)
    }

    @Test
    fun `progress is reported once per page with the total`() = runTest {
        val seen = mutableListOf<Pair<Int, Int>>()

        converter(FakeRasterizer(pages = 2, page = jpegPage())).exportFiles(
            source,
            "Progress",
            PdfToImagesOptions(),
            MemorySink(),
        ) { done, total -> seen += done to total }

        assertThat(seen).containsExactly(1 to 2, 2 to 2).inOrder()
    }

    @Test
    fun `a document with no pages is a NO_PAGES failure`() = runTest {
        val error = assertThrows(ConversionException::class.java) {
            kotlinx.coroutines.runBlocking {
                converter(FakeRasterizer(pages = 0, page = jpegPage())).exportFiles(
                    source,
                    "Empty",
                    PdfToImagesOptions(),
                    MemorySink(),
                )
            }
        }
        assertThat(error.failure).isEqualTo(ConversionFailure.NO_PAGES)
    }

    @Test
    fun `a page the renderer cannot draw is a RENDER_FAILED failure`() = runTest {
        val error = assertThrows(ConversionException::class.java) {
            kotlinx.coroutines.runBlocking {
                converter(FakeRasterizer(pages = 2, failingPages = setOf(1), page = jpegPage())).exportFiles(
                    source,
                    "Broken",
                    PdfToImagesOptions(),
                    MemorySink(),
                )
            }
        }
        assertThat(error.failure).isEqualTo(ConversionFailure.RENDER_FAILED)
    }

    @Test
    fun `a sink that refuses a file is a WRITE_FAILED failure`() = runTest {
        val refusing = PictureSink { _, _ -> null }

        val error = assertThrows(ConversionException::class.java) {
            kotlinx.coroutines.runBlocking {
                converter(FakeRasterizer(pages = 1, page = jpegPage())).exportFiles(
                    source,
                    "Refused",
                    PdfToImagesOptions(),
                    refusing,
                )
            }
        }
        assertThat(error.failure).isEqualTo(ConversionFailure.WRITE_FAILED)
    }

    @Test
    fun `a base name with path separators is sanitised before it becomes a file name`() = runTest {
        val sink = MemorySink()

        converter(FakeRasterizer(pages = 1, page = jpegPage())).exportFiles(
            source,
            "a/b:c",
            PdfToImagesOptions(),
            sink,
        )

        val name = sink.files.keys.single()
        assertThat(name).doesNotContain("/")
        assertThat(name).doesNotContain(":")
        assertThat(name).endsWith("_001.jpg")
    }

    @Test
    fun `the ZIP holds one entry per selected page`() = runTest {
        val output = ByteArrayOutputStream()

        val written = converter(FakeRasterizer(pages = 3, page = jpegPage())).exportZip(
            source,
            "Zipped",
            PdfToImagesOptions(format = PictureFormat.PNG, asZip = true, pages = PageRange.Span(1, 2)),
            output,
        )

        assertThat(written).isEqualTo(2)
        val names = mutableListOf<String>()
        ZipInputStream(output.toByteArray().inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                names += entry.name
                zip.closeEntry()
            }
        }
        assertThat(names).containsExactly("Zipped_001.png", "Zipped_002.png").inOrder()
    }

    @Test
    fun `the default options are JPG at 150 DPI, quality 90, every page, one file per page`() {
        val defaults = PdfToImagesOptions()
        assertThat(defaults.format).isEqualTo(PictureFormat.JPG)
        assertThat(defaults.dpi).isEqualTo(150)
        assertThat(defaults.quality).isEqualTo(90)
        assertThat(defaults.pages).isEqualTo(PageRange.All)
        assertThat(defaults.asZip).isFalse()
    }

    @Test
    fun `the resolutions offered include the default`() {
        assertThat(PdfToImagesOptions.DPI_CHOICES).contains(PdfToImagesOptions.DEFAULT_DPI)
    }

    @Test
    fun `page count comes from the rasterizer`() = runTest {
        assertThat(converter(FakeRasterizer(pages = 7, page = jpegPage())).pageCount(source)).isEqualTo(7)
    }
}

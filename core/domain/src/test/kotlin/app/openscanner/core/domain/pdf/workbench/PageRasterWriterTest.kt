// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.barcode.BarcodeDecoder
import app.openscanner.engine.barcode.BarcodeValue
import app.openscanner.engine.barcode.Symbology
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.TextRecognizer
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PdfAttachment
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfPageInfo
import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.PdfWriteResult
import app.openscanner.engine.pdf.RasterizedPage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A rasteriser whose pages are one byte each: the page's index. A page in [failing] has no picture. */
private class FakeRasterizer(private val pageCount: Int, private val failing: Set<Int> = emptySet()) : DocumentRasterizer {
    val rendered = mutableListOf<Int>()

    override suspend fun pageCount(file: File): Int = pageCount

    override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? {
        rendered += index
        if (index in failing) return null
        return RasterizedPage(byteArrayOf(index.toByte()), widthPx = 10 + index, heightPx = 20)
    }
}

/** An exporter that reads every page of the sequence it is given, and remembers them and the text it asked for. */
private class FakeExporter : PdfExporter {
    val written = mutableListOf<PdfPageImage>()
    var textLookups = 0
    var textAsked: Boolean = false

    override val engineVersion: String = "test"

    override suspend fun write(
        destination: String,
        title: String,
        pages: Sequence<PdfPageImage>,
        textFor: ((index: Int) -> List<PdfWord>)?,
        attachments: List<PdfAttachment>,
    ): PdfWriteResult {
        textAsked = textFor != null
        for (page in pages) written += page
        textFor?.let { lookup -> for (index in written.indices) lookup(index).also { textLookups++ } }
        return PdfWriteResult.Written(destination, 1L)
    }
}

/** Pixels that are all paper, unless [ink] is set: then a black square covers the middle of the page. */
private class FakePixels(private val ink: Boolean) : PixelCodec {
    override fun decode(jpeg: ByteArray): PixelImage? {
        val side = 100
        val rgb = ByteArray(side * side * 3) { 0xFF.toByte() }
        if (ink) {
            for (y in 30 until 70) {
                for (x in 30 until 70) {
                    val at = (y * side + x) * 3
                    rgb[at] = 0
                    rgb[at + 1] = 0
                    rgb[at + 2] = 0
                }
            }
        }
        return PixelImage(side, side, rgb)
    }

    override fun encode(image: PixelImage, quality: Int): ByteArray? = null
}

private class FakeBarcodes(private val available: Boolean, private val texts: List<String> = emptyList()) : BarcodeDecoder {
    override suspend fun isAvailable(): Boolean = available

    override suspend fun decode(luma: ByteArray, width: Int, height: Int): List<BarcodeValue> =
        texts.map { BarcodeValue(it, it.toByteArray(), Symbology.QR_CODE, FloatArray(8)) }
}

private class FakeRecognizer(private val outcome: OcrOutcome) : TextRecognizer {
    val requests = mutableListOf<OcrRequest>()
    override val engine: String = "fake"
    override val engineVersion: String = "1"
    override val isAvailable: Boolean = true
    override val supportedLanguages: Set<String> = setOf("en")

    override suspend fun recognize(request: OcrRequest): OcrOutcome {
        requests += request
        return outcome
    }
}

class PageRasterWriterTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file = File("/source.pdf")

    /** Three US Letter pages, the sizes a scan of letter paper has. */
    private val sourcePages = List(3) { PdfPageInfo(widthPt = 612f, heightPt = 792f, rotation = 0) }

    private fun writer(
        rasterizer: DocumentRasterizer = FakeRasterizer(pageCount = 3),
        exporter: PdfExporter = FakeExporter(),
        pixels: PixelCodec = FakePixels(ink = true),
        barcodes: BarcodeDecoder = FakeBarcodes(available = true),
        recognizer: TextRecognizer? = null,
        straighten: suspend (RasterizedPage) -> RasterizedPage = { it },
    ) = PageRasterWriter(
        rasterizer = rasterizer,
        exporter = exporter,
        straighten = straighten,
        pixels = pixels,
        barcodes = barcodes,
        recognizer = { recognizer },
        languages = { listOf("en") },
        dispatchers = TestDispatchers(eager = true),
        scratch = folder.newFolder("scratch"),
    )

    // ---------------------------------------------------------------- classifying

    @Test
    fun `a page of paper is blank`() = runTest {
        val kinds = writer(pixels = FakePixels(ink = false)).classify(file, listOf(0), detectSeparators = false)

        assertThat(kinds).containsExactly(PageKind.BLANK)
    }

    @Test
    fun `a page with ink on it is content`() = runTest {
        val kinds = writer(pixels = FakePixels(ink = true)).classify(file, listOf(0), detectSeparators = false)

        assertThat(kinds).containsExactly(PageKind.CONTENT)
    }

    @Test
    fun `a page whose barcode reads as the separator payload is a separator, even with ink on it`() = runTest {
        val kinds = writer(
            pixels = FakePixels(ink = true),
            barcodes = FakeBarcodes(available = true, texts = listOf("OS:SEP")),
        ).classify(file, listOf(0, 1), detectSeparators = true)

        assertThat(kinds).containsExactly(PageKind.SEPARATOR, PageKind.SEPARATOR).inOrder()
    }

    @Test
    fun `a barcode that is not the separator leaves the page as content`() = runTest {
        val kinds = writer(
            pixels = FakePixels(ink = true),
            barcodes = FakeBarcodes(available = true, texts = listOf("ABC-123")),
        ).classify(file, listOf(0), detectSeparators = true)

        assertThat(kinds).containsExactly(PageKind.CONTENT)
    }

    @Test
    fun `separators asked for without a barcode reader are not guessed at`() = runTest {
        val kinds = writer(barcodes = FakeBarcodes(available = false)).classify(file, listOf(0), detectSeparators = true)

        assertThat(kinds).isNull()
    }

    @Test
    fun `blank classification does not need the barcode reader`() = runTest {
        val kinds = writer(
            pixels = FakePixels(ink = false),
            barcodes = FakeBarcodes(available = false),
        ).classify(file, listOf(0), detectSeparators = false)

        assertThat(kinds).containsExactly(PageKind.BLANK)
    }

    @Test
    fun `a page that cannot be rendered for classification is content, so nothing is removed by mistake`() = runTest {
        val kinds = writer(rasterizer = FakeRasterizer(pageCount = 2, failing = setOf(1))).classify(
            file,
            listOf(1),
            detectSeparators = false,
        )

        assertThat(kinds).containsExactly(PageKind.CONTENT)
    }

    // ---------------------------------------------------------------- writing

    @Test
    fun `every page is written, in order, from its own picture`() = runTest {
        val exporter = FakeExporter()

        val result = writer(exporter = exporter).write(
            file,
            listOf(2, 0),
            RasterOptions(dpi = 200, deskew = false, ocr = false),
            "out.pdf",
            "t",
            sourcePages,
        )

        assertThat(result).isInstanceOf(PdfWriteResult.Written::class.java)
        assertThat(exporter.written.map { (it as PdfPageImage.Jpeg).bytes.single() }).containsExactly(2.toByte(), 0.toByte()).inOrder()
    }

    @Test
    fun `the page size follows the picture and the resolution, in points`() = runTest {
        val exporter = FakeExporter()

        writer(exporter = exporter).write(
            file,
            listOf(1),
            RasterOptions(dpi = 144, deskew = false, ocr = false),
            "out.pdf",
            "t",
            sourcePages,
        )

        val page = exporter.written.single() as PdfPageImage.Jpeg
        // The rasteriser gives 11 by 20 pixels for page 1; at 144 dpi that is 11 * 72 / 144 = 5.5 points wide.
        assertThat(page.widthPt).isWithin(1e-3f).of(5.5f)
        assertThat(page.heightPt).isWithin(1e-3f).of(10f)
    }

    @Test
    fun `a page asked for above the resolution cap keeps its size in points, not the size of the capped picture`() = runTest {
        val exporter = FakeExporter()
        // A page 100 by 10000 points: its longest edge is capped at 4000 pixels, so 600 dpi comes out as 28.8 dpi.
        val tall = listOf(PdfPageInfo(widthPt = 100f, heightPt = 10_000f, rotation = 0))

        writer(exporter = exporter).write(file, listOf(0), RasterOptions(dpi = 600, deskew = false, ocr = false), "out.pdf", "t", tall)

        // The rasteriser gives 10 by 20 pixels here; at 28.8 dpi that is 10 * 72 / 28.8 = 25 points wide and 50 points high.
        val page = exporter.written.single() as PdfPageImage.Jpeg
        assertThat(page.widthPt).isWithin(1e-3f).of(25f)
        assertThat(page.heightPt).isWithin(1e-3f).of(50f)
    }

    @Test
    fun `a page that cannot be drawn fails the whole write, so no file misses a page`() = runTest {
        val exporter = FakeExporter()

        val result = writer(
            rasterizer = FakeRasterizer(pageCount = 3, failing = setOf(1)),
            exporter = exporter,
        ).write(file, listOf(0, 1, 2), RasterOptions(dpi = 200, deskew = false, ocr = false), "out.pdf", "t", sourcePages)

        assertThat(result).isInstanceOf(PdfWriteResult.Failed::class.java)
        assertThat((result as PdfWriteResult.Failed).reasonKey).isEqualTo(PageRasterWriter.REASON_RENDER)
        assertThat(exporter.written).isEmpty()
    }

    @Test
    fun `the straightening is applied to every picture when deskew is asked for`() = runTest {
        val exporter = FakeExporter()
        var straightened = 0
        val straighten: suspend (RasterizedPage) -> RasterizedPage = { page ->
            straightened++
            RasterizedPage(byteArrayOf(9), page.widthPx, page.heightPx)
        }

        writer(exporter = exporter, straighten = straighten)
            .write(file, listOf(0, 1), RasterOptions(dpi = 200, deskew = true, ocr = false), "out.pdf", "t", sourcePages)

        assertThat(straightened).isEqualTo(2)
        assertThat(exporter.written.map { (it as PdfPageImage.Jpeg).bytes.single() }).containsExactly(9.toByte(), 9.toByte())
    }

    @Test
    fun `without deskew the straightening is not called`() = runTest {
        var straightened = 0

        writer(straighten = {
            straightened++
            it
        })
            .write(file, listOf(0), RasterOptions(dpi = 200, deskew = false, ocr = false), "out.pdf", "t", sourcePages)

        assertThat(straightened).isEqualTo(0)
    }

    @Test
    fun `without OCR the exporter is given no text layer`() = runTest {
        val exporter = FakeExporter()

        writer(exporter = exporter).write(
            file,
            listOf(0),
            RasterOptions(dpi = 200, deskew = false, ocr = false),
            "out.pdf",
            "t",
            sourcePages,
        )

        assertThat(exporter.textAsked).isFalse()
    }

    @Test
    fun `with OCR every page is read and the exporter is given a text layer per page`() = runTest {
        val exporter = FakeExporter()
        val recognizer = FakeRecognizer(OcrOutcome.NoText)

        val result = writer(exporter = exporter, recognizer = recognizer)
            .write(file, listOf(0, 2), RasterOptions(dpi = 200, deskew = false, ocr = true), "out.pdf", "t", sourcePages)

        assertThat(result).isInstanceOf(PdfWriteResult.Written::class.java)
        assertThat(recognizer.requests).hasSize(2)
        assertThat(recognizer.requests.all { it.languageTags == listOf("en") && !it.textOnly }).isTrue()
        assertThat(exporter.textAsked).isTrue()
        assertThat(exporter.textLookups).isEqualTo(2)
    }

    @Test
    fun `a page the recogniser fails on is written as a picture with no text, and the write goes on`() = runTest {
        val exporter = FakeExporter()

        val result = writer(exporter = exporter, recognizer = FakeRecognizer(OcrOutcome.Failed("ocr_failed")))
            .write(file, listOf(0, 1), RasterOptions(dpi = 200, deskew = false, ocr = true), "out.pdf", "t", sourcePages)

        assertThat(result).isInstanceOf(PdfWriteResult.Written::class.java)
        assertThat(exporter.written).hasSize(2)
    }

    @Test
    fun `OCR asked for on a device with no recogniser is refused before any page is drawn`() = runTest {
        val rasterizer = FakeRasterizer(pageCount = 1)

        val result = writer(rasterizer = rasterizer, recognizer = null)
            .write(file, listOf(0), RasterOptions(dpi = 200, deskew = false, ocr = true), "out.pdf", "t", sourcePages)

        assertThat(result).isInstanceOf(PdfWriteResult.Failed::class.java)
        assertThat((result as PdfWriteResult.Failed).reasonKey).isEqualTo(PageRasterWriter.REASON_OCR_UNAVAILABLE)
        assertThat(rasterizer.rendered).isEmpty()
    }

    @Test
    fun `the scratch pictures are removed once the write is done`() = runTest {
        val scratch = folder.newFolder("tidy")
        val writer = PageRasterWriter(
            rasterizer = FakeRasterizer(pageCount = 2),
            exporter = FakeExporter(),
            straighten = { it },
            pixels = FakePixels(ink = true),
            barcodes = FakeBarcodes(available = true),
            recognizer = { null },
            languages = { emptyList() },
            dispatchers = TestDispatchers(eager = true),
            scratch = scratch,
        )

        writer.write(file, listOf(0, 1), RasterOptions(dpi = 200, deskew = false, ocr = false), "out.pdf", "t", sourcePages)

        assertThat(scratch.listFiles()?.toList().orEmpty()).isEmpty()
    }
}

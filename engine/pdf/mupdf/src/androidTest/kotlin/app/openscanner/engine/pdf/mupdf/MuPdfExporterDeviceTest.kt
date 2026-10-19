// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.PdfAttachment
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The PDF writer, on the device, against two parsers that are not its own (M1 1.11-03, 1.11-04).
 *
 * What the writer promises is checked by reading the file back: MuPDF's own reader gives the page count, the page size and
 * the words with their boxes; the platform's `PdfRenderer` (a different PDF engine altogether) draws the page, which is the
 * check that the picture is where it should be and the right way round. The bytes themselves are checked for what only
 * bytes can show: that a JPEG went in unchanged, that the same input is the same file, that nothing is left beside it.
 */
@RunWith(AndroidJUnit4::class)
class MuPdfExporterDeviceTest {
    private val exporter = MuPdfExporter(TestDispatchers(eager = true))
    private lateinit var folder: File

    @Before
    fun folder() {
        val cache = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        folder = File(cache, "pdf-${System.nanoTime()}")
        folder.mkdirs()
    }

    /** A colour page: white paper with a dark block, as a real JPEG from the platform's encoder. */
    private fun colourJpeg(width: Int = 600, height: Int = 800): ByteArray {
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        canvas.drawRect(
            width / 4f, height / 4f, width * 3 / 4f, height / 2f,
            Paint().apply {
                color =
                    Color.rgb(200, 30, 30)
            },
        )
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
        return out.toByteArray()
    }

    private fun jpegPage(bytes: ByteArray = colourJpeg(), width: Int = 600, height: Int = 800) =
        PdfPageImage.Jpeg(bytes, width, height, widthPt = 300f, heightPt = 400f)

    private suspend fun write(name: String, pages: List<PdfPageImage>, text: List<List<PdfWord>>? = null): File {
        val target = File(folder, name)
        val result = exporter.write(target.absolutePath, "Test document", pages, text)
        assertTrue(result is PdfWriteResult.Written, "write failed: $result")
        return target
    }

    private fun <T> read(file: File, block: (Long) -> T): T {
        val handle = NativePdfReader.open(file.absolutePath)
        try {
            val why = NativePdfReader.lastError(handle)
            assertTrue(NativePdfReader.isOpen(handle), "MuPDF could not open the file: $why")
            return block(handle)
        } finally {
            NativePdfReader.close(handle)
        }
    }

    /** Draws page [index] with the platform renderer at its natural size. */
    private fun render(file: File, index: Int = 0): Bitmap {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { renderer ->
                renderer.openPage(index).use { page ->
                    val bitmap = createBitmap(page.width, page.height)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    return bitmap
                }
            }
        }
    }

    @Test
    fun theLinkedMuPdfIsTheVersionThePlanNames() {
        assertEquals("1.28.5", NativePdf.version())
    }

    @Test
    fun aSinglePageDocumentOpensInBothReadersAtTheRightSize() = runTest {
        val file = write("single.pdf", listOf(jpegPage()))

        read(file) { handle ->
            assertEquals(1, NativePdfReader.pageCount(handle))
            val size = NativePdfReader.pageSize(handle, 0)
            assertEquals(300f, size[0], 0.01f)
            assertEquals(400f, size[1], 0.01f)
        }
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfRenderer(descriptor).use { assertEquals(1, it.pageCount) }
        }
    }

    @Test
    fun theImageIsDrawnWhereItBelongsAndTheRightWayUp() = runTest {
        val file = write("picture.pdf", listOf(jpegPage()))

        val bitmap = render(file)

        // The red block is in the upper half, from a quarter to three quarters of the width.
        val inBlock = bitmap[bitmap.width / 2, bitmap.height * 3 / 8]
        val belowBlock = bitmap[bitmap.width / 2, bitmap.height * 3 / 4]
        assertTrue(Color.red(inBlock) > 150 && Color.green(inBlock) < 90, "no red block: ${inBlock.toString(16)}")
        assertTrue(Color.red(belowBlock) > 230 && Color.green(belowBlock) > 230, "no paper: ${belowBlock.toString(16)}")
    }

    @Test
    fun aJpegIsEmbeddedByteForByte() = runTest {
        val jpeg = colourJpeg()
        val file = write("passthrough.pdf", listOf(jpegPage(jpeg)))

        assertTrue(indexOf(file.readBytes(), jpeg) >= 0, "the JPEG's bytes are not in the file unchanged")
        assertTrue(String(file.readBytes(), Charsets.ISO_8859_1).contains("/DCTDecode"))
    }

    @Test
    fun aGreyJpegIsWrittenAsDeviceGrayAndAColourOneAsDeviceRgb() = runTest {
        val grey = InstrumentationRegistry.getInstrumentation().context.assets.open("gray64.jpg").readBytes()
        val greyFile = write("grey.pdf", listOf(PdfPageImage.Jpeg(grey, 64, 64, 100f, 100f)))
        val colourFile = write("colour.pdf", listOf(jpegPage()))

        val greyText = String(greyFile.readBytes(), Charsets.ISO_8859_1)
        val colourText = String(colourFile.readBytes(), Charsets.ISO_8859_1)
        assertTrue(greyText.contains("/DeviceGray") && !greyText.contains("/DeviceRGB"), "a grey scan must stay grey")
        assertTrue(colourText.contains("/DeviceRGB"))
        // The grey page still draws: the black block is dark, the margin is white.
        val bitmap = render(greyFile)
        assertTrue(Color.red(bitmap[bitmap.width / 2, bitmap.height / 2]) < 60)
        assertTrue(Color.red(bitmap[2, 2]) > 230)
    }

    @Test
    fun attachedFilesAreListedInTheEmbeddedFilesTreeAndTheSameAttachmentIsTheSameBytes() = runTest {
        val record = PdfAttachment(
            "manifest.json",
            "application/json",
            """{"format":"openscanner-evidence"}""".toByteArray(),
        )
        val signature = PdfAttachment("manifest.sig", "text/plain", "c2lnbmF0dXJl".toByteArray())
        suspend fun once(name: String): File {
            val file = File(folder, name)
            val result = exporter.write(
                file.absolutePath, "Evidence", sequenceOf(jpegPage()), null, listOf(signature, record),
            )
            assertTrue(result is PdfWriteResult.Written, "write failed: $result")
            return file
        }

        val first = once("attached-1.pdf")
        val raw = first.readBytes().toString(Charsets.ISO_8859_1)

        assertTrue("/EmbeddedFiles" in raw)
        assertTrue("manifest.json" in raw && "manifest.sig" in raw)
        // Sorted, as a name tree's leaves must be.
        assertTrue(raw.indexOf("(manifest.json)") < raw.indexOf("(manifest.sig)"))
        assertTrue(first.readBytes().contentEquals(once("attached-2.pdf").readBytes()))
    }

    @Test
    fun theSameInputIsTheSameBytes() = runTest {
        val pages = listOf(jpegPage(), jpegPage(colourJpeg(300, 400), 300, 400))
        val words = listOf(listOf(PdfWord("Invoice", 0.1f, 0.1f, 0.4f, 0.14f)), emptyList())

        val first = write("a.pdf", pages, words)
        val second = write("b.pdf", pages, words)

        assertTrue(first.readBytes().contentEquals(second.readBytes()), "two writes of one input differ")
        assertFalse(String(first.readBytes(), Charsets.ISO_8859_1).contains("/CreationDate"))
    }

    @Test
    fun aBilevelPageIsGroup4AndDrawsBlackOnWhite() = runTest {
        val width = 1000
        val height = 1400
        val stride = (width + 7) / 8
        val bits = ByteArray(stride * height) { 0xFF.toByte() } // all white
        // A black bar across rows 400..600 from column 200 to 800, and a black block in the top-left corner.
        for (row in 400 until 600) {
            for (column in 200 until 800) {
                bits[row * stride + column / 8] =
                    (bits[row * stride + column / 8].toInt() and (0x80 shr (column % 8)).inv()).toByte()
            }
        }
        for (row in 0 until 100) {
            for (column in 0 until 100) {
                bits[row * stride + column / 8] =
                    (bits[row * stride + column / 8].toInt() and (0x80 shr (column % 8)).inv()).toByte()
            }
        }
        val page = PdfPageImage.Bilevel(bits, width, height, widthPt = 500f, heightPt = 700f)

        val file = write("bilevel.pdf", listOf(page))

        val text = String(file.readBytes(), Charsets.ISO_8859_1)
        assertTrue(text.contains("/CCITTFaxDecode"), "a bilevel page must be encoded as Group 4 fax")
        assertTrue(file.length() < 8_000, "a mostly white bilevel page should be a few kilobytes, was ${file.length()}")
        val bitmap = render(file)
        val scaleX = bitmap.width / 500f
        val scaleY = bitmap.height / 700f
        // The bar: 200..800 of 1000 columns is 100..400 pt; rows 400..600 of 1400 is 200..300 pt from the top.
        fun red(x: Int, y: Int) = Color.red(bitmap[(x * scaleX).toInt(), (y * scaleY).toInt()])
        assertTrue(red(250, 250) < 60, "the bar is not black")
        assertTrue(red(250, 500) > 230, "paper is not white")
        // The corner block is at the top-left, which is what proves rows are not flipped.
        assertTrue(red(20, 20) < 60, "the corner block is missing")
        assertTrue(red(20, 680) > 230, "the bottom corner is not white")
    }

    @Test
    fun anInvisibleTextLayerIsSelectableAsUnicodeAndSitsOnItsBoxes() = runTest {
        val words = listOf(
            PdfWord("Invoice", 0.10f, 0.10f, 0.35f, 0.14f),
            PdfWord("Café", 0.40f, 0.10f, 0.60f, 0.14f),
            PdfWord("日本語", 0.10f, 0.30f, 0.40f, 0.36f),
            PdfWord("Привет", 0.50f, 0.30f, 0.85f, 0.35f),
            PdfWord("مرحبا", 0.10f, 0.50f, 0.40f, 0.54f),
        )
        val file = write("text.pdf", listOf(jpegPage()), listOf(words))

        read(file) { handle ->
            val found = NativePdfReader.words(handle, 0)
            val extracted = (found.indices step 2).map { found[it] as String }
            val boxes = (found.indices step 2).associate { (found[it] as String) to (found[it + 1] as FloatArray) }
            words.forEach { word ->
                assertTrue(word.text in extracted, "'${word.text}' did not extract; got $extracted")
                val box = boxes.getValue(word.text)
                // MuPDF reports points from the top-left on a 300 x 400 page.
                val wanted = floatArrayOf(word.left * 300f, word.top * 400f, word.right * 300f, word.bottom * 400f)
                val iou = overlap(box, wanted)
                assertTrue(iou >= 0.8f, "'${word.text}' is at ${box.toList()}, not ${wanted.toList()} (IoU $iou)")
            }
        }
    }

    @Test
    fun aPageWithNoTextStillCarriesTheSameStructureWhenOcrWasAsked() = runTest {
        val withLayer = write("layer.pdf", listOf(jpegPage()), listOf(emptyList()))

        // The font is there although no word is: the file's structure does not depend on whether OCR found anything.
        assertTrue(String(withLayer.readBytes(), Charsets.ISO_8859_1).contains("OpenScannerGlyphless"))
        read(withLayer) { assertEquals(0, NativePdfReader.words(it, 0).size) }
    }

    @Test
    fun anEmptyPageListFailsAndWritesNothing() = runTest {
        val target = File(folder, "empty.pdf")

        val result = exporter.write(target.absolutePath, "Empty", emptyList<PdfPageImage>())

        assertTrue(result is PdfWriteResult.Failed)
        assertFalse(target.exists())
        assertFalse(File(folder, "empty.pdf.tmp").exists())
    }

    @Test
    fun theFileReplacesAnExistingOneAndLeavesNoTemporaryBeside() = runTest {
        val target = File(folder, "replace.pdf")
        target.writeBytes(byteArrayOf(1, 2, 3))

        write("replace.pdf", listOf(jpegPage()))

        assertTrue(String(target.readBytes(), Charsets.ISO_8859_1).startsWith("%PDF-"))
        assertEquals(listOf("replace.pdf"), folder.list()!!.toList())
    }

    private fun overlap(a: FloatArray, b: FloatArray): Float {
        val w = min(a[2], b[2]) - max(a[0], b[0])
        val h = min(a[3], b[3]) - max(a[1], b[1])
        if (w <= 0f || h <= 0f) return 0f
        val inter = w * h
        val union = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
        return inter / union
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (start in 0..(haystack.size - needle.size)) {
            for (offset in needle.indices) if (haystack[start + offset] != needle[offset]) continue@outer
            return start
        }
        return -1
    }
}

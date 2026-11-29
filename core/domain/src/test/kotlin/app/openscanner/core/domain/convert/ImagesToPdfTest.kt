// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.imaging.ImageImporter
import app.openscanner.engine.imaging.ImportedImage
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.PdfWriteResult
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

/**
 * Pictures to a PDF (FR-CNV-001): page size, orientation, margins, the skipped pictures and the failures.
 *
 * Runs under Robolectric with the native graphics, because the pages are real JPEG bitmaps that the tests decode again
 * to look at their pixels. It has not been run in this environment; the orchestrator's host lane runs it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImagesToPdfTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val dispatchers = TestDispatchers(eager = true)

    /** Answers from a map of file name to picture. A name that is not in the map cannot be read. */
    private class FakeImporter(private val pictures: Map<String, ImportedImage>) : ImageImporter {
        override suspend fun import(file: File, maxLongEdgePx: Int): ImportedImage? = pictures[file.name]
    }

    /** Records what the PDF writer was given, and writes nothing. */
    private class RecordingPdf(private val fail: Boolean = false) : PdfExporter {
        override val engineVersion: String = "recording"
        var written: List<PdfPageImage> = emptyList()
        var destination: String? = null

        override suspend fun write(
            destination: String,
            title: String,
            pages: Sequence<PdfPageImage>,
            textFor: ((index: Int) -> List<PdfWord>)?,
            attachments: List<app.openscanner.engine.pdf.PdfAttachment>,
        ): PdfWriteResult {
            this.destination = destination
            written = pages.toList()
            return if (fail) PdfWriteResult.Failed("pdf_write_failed") else PdfWriteResult.Written(destination, 1L)
        }
    }

    private fun jpeg(width: Int, height: Int, color: Int = Color.BLUE): ByteArray {
        val bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun picture(name: String, width: Int, height: Int, color: Int = Color.BLUE) =
        name to ImportedImage(jpeg(width, height, color), width, height)

    private fun sources(vararg names: String) = names.map { ImageSource(File(temp.root, it), it) }

    private fun converter(pdf: PdfExporter, vararg pictures: Pair<String, ImportedImage>) =
        ImagesToPdf(FakeImporter(pictures.toMap()), pdf, dispatchers)

    @Test
    fun `one page per picture, in the order given`() = runTest {
        val pdf = RecordingPdf()
        val result = converter(pdf, picture("a.jpg", 800, 1000), picture("b.jpg", 900, 600)).build(
            sources("a.jpg", "b.jpg"),
            ImagesToPdfOptions(),
            "Two",
            File(temp.root, "out/two.pdf"),
        )

        assertThat(result.pageCount).isEqualTo(2)
        assertThat(result.skipped).isEmpty()
        assertThat(pdf.written).hasSize(2)
    }

    @Test
    fun `the PDF is written to the destination and the path is returned`() = runTest {
        val pdf = RecordingPdf()
        val destination = File(temp.root, "nested/dir/out.pdf")
        val result = converter(pdf, picture("a.jpg", 100, 100)).build(
            sources("a.jpg"),
            ImagesToPdfOptions(),
            "One",
            destination,
        )

        assertThat(pdf.destination).isEqualTo(destination.absolutePath)
        assertThat(result.path).isEqualTo(destination.absolutePath)
        assertThat(destination.parentFile!!.isDirectory).isTrue()
    }

    @Test
    fun `A4 pages are 200 DPI A4 in portrait for a tall picture`() = runTest {
        val pdf = RecordingPdf()
        converter(pdf, picture("tall.jpg", 600, 1200)).build(
            sources("tall.jpg"),
            ImagesToPdfOptions(pageSize = ImagePageSize.A4, orientation = PageOrientation.AUTO),
            "Tall",
            File(temp.root, "tall.pdf"),
        )

        val page = pdf.written.single()
        assertThat(page.widthPx).isEqualTo(1654)
        assertThat(page.heightPx).isEqualTo(2339)
        assertThat(page.widthPt).isWithin(0.5f).of(595.3f)
        assertThat(page.heightPt).isWithin(0.5f).of(841.9f)
    }

    @Test
    fun `AUTO orientation turns a wide picture onto a landscape page`() = runTest {
        val pdf = RecordingPdf()
        converter(pdf, picture("wide.jpg", 1600, 900)).build(
            sources("wide.jpg"),
            ImagesToPdfOptions(pageSize = ImagePageSize.A4, orientation = PageOrientation.AUTO),
            "Wide",
            File(temp.root, "wide.pdf"),
        )

        val page = pdf.written.single()
        assertThat(page.widthPx).isEqualTo(2339)
        assertThat(page.heightPx).isEqualTo(1654)
    }

    @Test
    fun `an explicit portrait orientation overrides a wide picture`() = runTest {
        val pdf = RecordingPdf()
        converter(pdf, picture("wide.jpg", 1600, 900)).build(
            sources("wide.jpg"),
            ImagesToPdfOptions(pageSize = ImagePageSize.A4, orientation = PageOrientation.PORTRAIT),
            "Wide",
            File(temp.root, "wide.pdf"),
        )

        val page = pdf.written.single()
        assertThat(page.widthPx).isEqualTo(1654)
        assertThat(page.heightPx).isEqualTo(2339)
    }

    @Test
    fun `Letter pages are 200 DPI Letter`() = runTest {
        val pdf = RecordingPdf()
        converter(pdf, picture("a.jpg", 600, 800)).build(
            sources("a.jpg"),
            ImagesToPdfOptions(pageSize = ImagePageSize.LETTER),
            "Letter",
            File(temp.root, "letter.pdf"),
        )

        val page = pdf.written.single()
        // US Letter is 8.5 by 11 inches, so at 200 DPI it is exactly 1700 by 2200 pixels.
        assertThat(page.widthPx).isEqualTo(1700)
        assertThat(page.heightPx).isEqualTo(2200)
    }

    @Test
    fun `original size keeps the picture's own pixels and nominal 150 DPI points`() = runTest {
        val pdf = RecordingPdf()
        val source = picture("photo.jpg", 1200, 800)
        converter(pdf, source).build(
            sources("photo.jpg"),
            ImagesToPdfOptions(pageSize = ImagePageSize.ORIGINAL),
            "Photo",
            File(temp.root, "photo.pdf"),
        )

        val page = pdf.written.single()
        assertThat(page.widthPx).isEqualTo(1200)
        assertThat(page.heightPx).isEqualTo(800)
        assertThat(page.widthPt).isWithin(0.01f).of(576f)
        assertThat(page.heightPt).isWithin(0.01f).of(384f)
        // Not re-encoded: the page carries the picture's own JPEG bytes.
        assertThat((page as PdfPageImage.Jpeg).bytes).isEqualTo(source.second.jpeg)
    }

    @Test
    fun `the picture is centred, and a large margin leaves a white border`() = runTest {
        val pdf = RecordingPdf()
        converter(pdf, picture("square.jpg", 500, 500, Color.BLUE)).build(
            sources("square.jpg"),
            ImagesToPdfOptions(pageSize = ImagePageSize.A4, margin = PageMargin.LARGE),
            "Square",
            File(temp.root, "square.pdf"),
        )

        val decoded = decode(pdf.written.single())
        // The top edge sits inside the margin, so it is paper white; the centre is the blue picture.
        assertThat(pixel(decoded, decoded.width / 2, 2).isWhite()).isTrue()
        assertThat(pixel(decoded, decoded.width / 2, decoded.height / 2).isBlue()).isTrue()
    }

    @Test
    fun `no margin lets a square picture fill the page width, with white above and below`() = runTest {
        val pdf = RecordingPdf()
        converter(pdf, picture("square.jpg", 500, 500, Color.BLUE)).build(
            sources("square.jpg"),
            ImagesToPdfOptions(pageSize = ImagePageSize.LETTER, margin = PageMargin.NONE),
            "Square",
            File(temp.root, "square.pdf"),
        )

        val decoded = decode(pdf.written.single())
        // Letter is taller than it is wide, so the square fills the full width and is centred vertically: the edge
        // pixels at the side are picture, and the band above the picture is paper.
        assertThat(pixel(decoded, 1, decoded.height / 2).isBlue()).isTrue()
        assertThat(pixel(decoded, decoded.width / 2, 10).isWhite()).isTrue()
    }

    @Test
    fun `a picture no decoder can read is skipped and named`() = runTest {
        val pdf = RecordingPdf()
        val result = converter(pdf, picture("good.jpg", 100, 100)).build(
            sources("good.jpg", "broken.bin"),
            ImagesToPdfOptions(),
            "Mixed",
            File(temp.root, "mixed.pdf"),
        )

        assertThat(result.pageCount).isEqualTo(1)
        assertThat(result.skipped).containsExactly("broken.bin")
    }

    @Test
    fun `no pictures at all is a NO_IMAGES failure`() = runTest {
        val error = assertThrows(ConversionException::class.java) {
            kotlinx.coroutines.runBlocking {
                converter(RecordingPdf()).build(emptyList(), ImagesToPdfOptions(), "None", File(temp.root, "x.pdf"))
            }
        }
        assertThat(error.failure).isEqualTo(ConversionFailure.NO_IMAGES)
    }

    @Test
    fun `pictures that all fail to read are a NO_READABLE_IMAGES failure`() = runTest {
        val error = assertThrows(ConversionException::class.java) {
            kotlinx.coroutines.runBlocking {
                converter(RecordingPdf()).build(
                    sources("a.bin", "b.bin"),
                    ImagesToPdfOptions(),
                    "Bad",
                    File(temp.root, "bad.pdf"),
                )
            }
        }
        assertThat(error.failure).isEqualTo(ConversionFailure.NO_READABLE_IMAGES)
    }

    @Test
    fun `a writer failure is a WRITE_FAILED failure`() = runTest {
        val error = assertThrows(ConversionException::class.java) {
            kotlinx.coroutines.runBlocking {
                converter(RecordingPdf(fail = true), picture("a.jpg", 100, 100)).build(
                    sources("a.jpg"),
                    ImagesToPdfOptions(),
                    "Fails",
                    File(temp.root, "fails.pdf"),
                )
            }
        }
        assertThat(error.failure).isEqualTo(ConversionFailure.WRITE_FAILED)
    }

    @Test
    fun `a write that fails leaves no PDF at the destination`() = runTest {
        val partial = object : PdfExporter {
            override val engineVersion: String = "partial"

            override suspend fun write(
                destination: String,
                title: String,
                pages: Sequence<PdfPageImage>,
                textFor: ((index: Int) -> List<PdfWord>)?,
                attachments: List<app.openscanner.engine.pdf.PdfAttachment>,
            ): PdfWriteResult {
                File(destination).writeBytes(byteArrayOf(1, 2, 3))
                return PdfWriteResult.Failed("pdf_write_failed")
            }
        }
        val destination = File(temp.root, "partial.pdf")

        assertThrows(ConversionException::class.java) {
            kotlinx.coroutines.runBlocking {
                converter(partial, picture("a.jpg", 100, 100)).build(sources("a.jpg"), ImagesToPdfOptions(), "Partial", destination)
            }
        }

        assertThat(destination.exists()).isFalse()
    }

    @Test
    fun `the quality setting is clamped and applied to fitted pages`() = runTest {
        val low = RecordingPdf()
        val high = RecordingPdf()
        val source = picture("a.jpg", 1000, 1400)
        converter(low, source).build(
            sources("a.jpg"),
            ImagesToPdfOptions(quality = 10),
            "Low",
            File(temp.root, "low.pdf"),
        )
        converter(high, source).build(
            sources("a.jpg"),
            ImagesToPdfOptions(quality = 100),
            "High",
            File(temp.root, "high.pdf"),
        )

        val lowBytes = (low.written.single() as PdfPageImage.Jpeg).bytes
        val highBytes = (high.written.single() as PdfPageImage.Jpeg).bytes
        assertThat(lowBytes.size).isLessThan(highBytes.size)
    }

    @Test
    fun `the default options are A4 with a small margin at quality 90`() {
        val defaults = ImagesToPdfOptions()
        assertThat(defaults.pageSize).isEqualTo(ImagePageSize.A4)
        assertThat(defaults.orientation).isEqualTo(PageOrientation.AUTO)
        assertThat(defaults.margin).isEqualTo(PageMargin.SMALL)
        assertThat(defaults.quality).isEqualTo(90)
    }

    @Test
    fun `margins are in points and grow in order`() {
        assertThat(PageMargin.NONE.points).isEqualTo(0f)
        assertThat(PageMargin.SMALL.points).isLessThan(PageMargin.LARGE.points)
    }

    @Test
    fun `the workspace hands out unique files with the extension asked for`() {
        val workspace = ConversionWorkspace(File(temp.root, "conversions"))
        val first = workspace.newFile("pdf")
        val second = workspace.newFile("pdf")

        assertThat(first.name).endsWith(".pdf")
        assertThat(first).isNotEqualTo(second)
        assertThat(first.parentFile!!.isDirectory).isTrue()
    }

    private fun decode(page: PdfPageImage): Bitmap {
        val bytes = (page as PdfPageImage.Jpeg).bytes
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    private fun pixel(bitmap: Bitmap, x: Int, y: Int): Int = bitmap[x, y]

    private fun Int.isWhite(): Boolean = Color.red(this) > 235 && Color.green(this) > 235 && Color.blue(this) > 235

    private fun Int.isBlue(): Boolean = Color.blue(this) > 200 && Color.red(this) < 80 && Color.green(this) < 80
}

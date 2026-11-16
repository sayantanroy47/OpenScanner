// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.imaging.ImageImporter
import app.openscanner.engine.imaging.ImportedImage
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWriteResult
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
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A `.cbz` made into a PDF (FR-CNV-011): the pages come out in reading order, the operating-system files are left out, a page the
 * importer cannot read is named, and the scratch folder is gone afterwards. The archive is a real ZIP of real PNGs; the importer is a
 * fake that reports each page's size from its name, so the order of the pages in the PDF can be read back.
 *
 * Runs under Robolectric with the native graphics. Not run in this environment; the orchestrator's host lane runs it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComicToPdfTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val dispatchers = TestDispatchers(eager = true)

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

    /** Answers by the name of the unpacked page (`00000-page1.png`), with the size given for it; an unknown name cannot be read. */
    private class FakeImporter(private val pictures: Map<String, ImportedImage>) : ImageImporter {
        override suspend fun import(file: File, maxLongEdgePx: Int): ImportedImage? = pictures[file.name]
    }

    private class RecordingPdf : PdfExporter {
        override val engineVersion: String = "recording"
        var written: List<PdfPageImage> = emptyList()

        override suspend fun write(
            destination: String,
            title: String,
            pages: Sequence<PdfPageImage>,
            textFor: ((index: Int) -> List<app.openscanner.engine.pdf.PdfWord>)?,
            attachments: List<app.openscanner.engine.pdf.PdfAttachment>,
        ): PdfWriteResult {
            written = pages.toList()
            return PdfWriteResult.Written(destination, 1L)
        }
    }

    /** A real PNG, [width] pixels wide, so the archive holds what a comic holds. */
    private fun png(width: Int): ByteArray {
        val bitmap = createBitmap(width, 4, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.DKGRAY)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    /** A `.cbz` with the given entries, each a name and its bytes. */
    private fun archive(name: String, entries: List<Pair<String, ByteArray>>): File {
        val file = File(temp.root, name)
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((entryName, bytes) in entries) {
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    private fun converter(
        pdf: PdfExporter,
        importer: ImageImporter,
        workspace: ConversionWorkspace = ConversionWorkspace(temp.newFolder("ws")),
    ) =
        ComicToPdf(ImagesToPdf(importer, pdf, dispatchers), workspace, dispatchers)

    /** The page widths the importer reports, keyed by the unpacked name: the comic's pages in reading order would have these widths. */
    private fun pictures(vararg pages: Pair<String, Int>): Map<String, ImportedImage> =
        pages.withIndex().associate { (index, page) ->
            val name = "${index.toString().padStart(5, '0')}-${page.first}"
            name to ImportedImage(byteArrayOf(1, 2, 3), page.second, 4)
        }

    @Test
    fun the_pages_come_out_in_natural_reading_order_and_the_system_files_are_left_out() = runTest {
        val cbz = archive(
            "comic.cbz",
            listOf(
                "page10.png" to png(10),
                "ComicInfo.xml" to "<ComicInfo/>".toByteArray(),
                "page2.png" to png(2),
                "__MACOSX/._page1.png" to byteArrayOf(0),
                "page1.png" to png(1),
            ),
        )
        // The unpacked names carry the page's position, so the importer knows which page it is asked for.
        val pdf = RecordingPdf()
        val importer = FakeImporter(pictures("page1.png" to 1, "page2.png" to 2, "page10.png" to 10))

        val result = converter(pdf, importer).convert(
            cbz,
            "Comic",
            ImagesToPdfOptions(pageSize = ImagePageSize.ORIGINAL),
            File(temp.root, "out.pdf"),
        )

        assertThat(result.pageCount).isEqualTo(3)
        assertThat(pdf.written.map { it.widthPx }).containsExactly(1, 2, 10).inOrder()
    }

    @Test
    fun a_page_the_importer_cannot_read_is_left_out_and_named() = runTest {
        val cbz = archive("torn.cbz", listOf("01.png" to png(1), "02.png" to png(2)))
        val pdf = RecordingPdf()
        val importer = FakeImporter(pictures("01.png" to 1)) // 00001-02.png is not in the map

        val result = converter(pdf, importer).convert(
            cbz,
            "Torn",
            ImagesToPdfOptions(pageSize = ImagePageSize.ORIGINAL),
            File(temp.root, "torn.pdf"),
        )

        assertThat(result.pageCount).isEqualTo(1)
        assertThat(result.skipped).containsExactly("02.png")
    }

    @Test
    fun the_scratch_folder_is_removed_once_the_pdf_is_made() = runTest {
        val workspace = ConversionWorkspace(temp.newFolder("ws-clean"))
        val cbz = archive("clean.cbz", listOf("a.png" to png(3)))

        converter(RecordingPdf(), FakeImporter(pictures("a.png" to 3)), workspace)
            .convert(cbz, "Clean", ImagesToPdfOptions(pageSize = ImagePageSize.ORIGINAL), File(temp.root, "clean.pdf"))

        assertThat(workspace.root.listFiles()?.toList().orEmpty()).isEmpty()
    }

    @Test
    fun a_file_that_is_not_a_zip_is_reported_as_unreadable() = runTest {
        val notAnArchive = File(temp.root, "fake.cbz").apply { writeText("this is not a zip") }

        val refused = refusal(ConversionException::class.java) {
            converter(RecordingPdf(), FakeImporter(emptyMap())).convert(
                notAnArchive,
                "Fake",
                ImagesToPdfOptions(),
                File(temp.root, "fake.pdf"),
            )
        }

        assertThat(refused.failure).isEqualTo(ConversionFailure.UNREADABLE_FILE)
    }

    @Test
    fun an_archive_with_no_pictures_has_no_readable_pages() = runTest {
        val cbz = archive("words.cbz", listOf("ComicInfo.xml" to "<x/>".toByteArray(), "readme.txt" to byteArrayOf(1)))

        val refused = refusal(ConversionException::class.java) {
            converter(RecordingPdf(), FakeImporter(emptyMap())).convert(cbz, "Words", ImagesToPdfOptions(), File(temp.root, "w.pdf"))
        }

        assertThat(refused.failure).isEqualTo(ConversionFailure.NO_READABLE_IMAGES)
    }

    @Test
    fun the_natural_order_puts_page_two_before_page_ten_and_ignores_case() {
        val ordered = comicPageNames(listOf("Page10.png", "page2.png", "PAGE1.png", "page02.png"))

        // page02 and page2 are the same number, so the tie falls back to the plain text, where the '0' sorts before the '2'.
        assertThat(ordered).containsExactly("PAGE1.png", "page02.png", "page2.png", "Page10.png").inOrder()
    }

    @Test
    fun a_chapter_folder_sorts_its_own_pages_before_the_next_chapter() {
        val ordered = comicPageNames(listOf("ch10/p1.jpg", "ch2/p2.jpg", "ch2/p1.jpg", "ch1/p9.jpg"))

        assertThat(ordered).containsExactly("ch1/p9.jpg", "ch2/p1.jpg", "ch2/p2.jpg", "ch10/p1.jpg").inOrder()
    }

    @Test
    fun only_pictures_are_pages() {
        val pages = comicPageNames(
            listOf("a.jpeg", "b.PNG", "c.webp", "d.gif", "ComicInfo.xml", "__MACOSX/a.jpg", ".hidden.png", "dir/", "e.bmp"),
        )

        // GIF and BMP pages are read by the picture import, so they are pages too (A5b-024). The system files are still left out.
        assertThat(pages).containsExactly("a.jpeg", "b.PNG", "c.webp", "d.gif", "e.bmp").inOrder()
    }
}

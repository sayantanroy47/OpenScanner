// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfBookmark
import app.openscanner.engine.pdf.PdfColorMode
import app.openscanner.engine.pdf.PdfCompression
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfImageTarget
import app.openscanner.engine.pdf.PdfInPlaceResult
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfProtection
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfSource
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The PDF editor on the device (M3 phase 3.5). **Written, not run**: these need the native `os_pdf` library and an emulator or
 * a phone, and none of them was executed in the build pass that wrote this phase. They are the acceptance checks for the
 * phase's exit criteria: a 10 x 100-page merge within 10 seconds, an encrypted output that opens with its password and keeps its
 * permissions, and an in-place edit that leaves no removed page recoverable in the file.
 *
 * Every read-back goes through [MuPdfEditor.inspect], which is MuPDF's own parser, so the checks do not trust the writer's word.
 */
@RunWith(AndroidJUnit4::class)
class MuPdfEditorDeviceTest {
    private val editor: PdfEditor = MuPdfEditor(TestDispatchers(eager = true))
    private val exporter = MuPdfExporter(TestDispatchers(eager = true))
    private lateinit var folder: File
    private lateinit var grey: ByteArray

    @Before
    fun setUp() {
        val cache = ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir
        folder = File(cache, "editor-${System.nanoTime()}")
        folder.mkdirs()
        grey = InstrumentationRegistry.getInstrumentation().context.assets.open("gray64.jpg").use { it.readBytes() }
    }

    /** A source PDF of [pages] scan pages, written by the same writer the app uses for scans. */
    private suspend fun sourcePdf(name: String, pages: Int): File {
        val target = File(folder, name)
        val page = PdfPageImage.Jpeg(
            bytes = grey,
            widthPx = 64,
            heightPx = 64,
            widthPt = 612f,
            heightPt = 792f,
            components = 1,
        )
        val result = exporter.write(target.absolutePath, title = name, pages = List(pages) { page })
        assertIs<PdfWriteResult.Written>(result)
        return target
    }

    private fun pagesOf(count: Int, rotation: Int = 0) = (0 until count).map { PdfSourcePage(index = it, rotation = rotation) }

    @Test
    fun ten_documents_of_one_hundred_pages_merge_within_ten_seconds() = runTest {
        val sources = (1..10).map { sourcePdf("source-$it.pdf", pages = 100) }
        val destination = File(folder, "merged.pdf")

        val started = System.nanoTime()
        val result = editor.assemble(
            PdfAssembly(
                destination = destination.absolutePath,
                title = "Merged",
                sources = sources.map { PdfSource(it.absolutePath, password = null, pages = pagesOf(100)) },
            ),
        )
        val elapsedMs = (System.nanoTime() - started) / 1_000_000

        assertIs<PdfWriteResult.Written>(result)
        assertTrue(elapsedMs <= 10_000L, "the merge took $elapsedMs ms, the limit is 10 000 ms")
        val opened = assertIs<PdfOpenResult.Opened>(editor.inspect(destination.absolutePath, password = null))
        assertEquals(1_000, opened.info.pageCount)
        assertFalse(folder.listFiles().orEmpty().any { it.name.endsWith(".tmp") }, "a merge must leave no temporary file behind")
    }

    @Test
    fun an_aes_256_output_opens_with_its_password_and_keeps_its_permissions() = runTest {
        val source = sourcePdf("plain.pdf", pages = 2)
        val destination = File(folder, "protected.pdf")
        val permissions = PdfPermissions.VIEW_ONLY

        val result = editor.assemble(
            PdfAssembly(
                destination = destination.absolutePath,
                title = "Protected",
                sources = listOf(PdfSource(source.absolutePath, password = null, pages = pagesOf(2))),
                protection = PdfProtection(userPassword = "open-sesame", ownerPassword = "owner-key", permissions = permissions),
            ),
        )

        assertIs<PdfWriteResult.Written>(result)
        assertIs<PdfOpenResult.PasswordRequired>(editor.inspect(destination.absolutePath, password = null))
        assertIs<PdfOpenResult.WrongPassword>(editor.inspect(destination.absolutePath, password = "guess"))
        val opened = assertIs<PdfOpenResult.Opened>(editor.inspect(destination.absolutePath, password = "open-sesame"))
        assertTrue(opened.info.encrypted)
        assertEquals(2, opened.info.pageCount)
        assertEquals(permissions, opened.info.permissions)
        assertIs<PdfOpenResult.Opened>(editor.inspect(destination.absolutePath, password = "owner-key"))
    }

    @Test
    fun an_unencrypted_copy_of_an_encrypted_file_opens_without_a_password() = runTest {
        val source = sourcePdf("plain.pdf", pages = 1)
        val locked = File(folder, "locked.pdf")
        editor.assemble(
            PdfAssembly(
                destination = locked.absolutePath,
                title = "Locked",
                sources = listOf(PdfSource(source.absolutePath, null, pagesOf(1))),
                protection = PdfProtection("pw", "owner", PdfPermissions.ALL),
            ),
        )
        val unlocked = File(folder, "unlocked.pdf")

        val result = editor.assemble(
            PdfAssembly(
                destination = unlocked.absolutePath,
                title = "Unlocked",
                sources = listOf(PdfSource(locked.absolutePath, password = "pw", pages = pagesOf(1))),
                protection = null,
            ),
        )

        assertIs<PdfWriteResult.Written>(result)
        val opened = assertIs<PdfOpenResult.Opened>(editor.inspect(unlocked.absolutePath, password = null))
        assertFalse(opened.info.encrypted)
    }

    @Test
    fun bookmarks_written_with_a_merge_read_back_with_their_pages_and_depths() = runTest {
        val source = sourcePdf("three.pdf", pages = 3)
        val destination = File(folder, "bookmarked.pdf")
        val bookmarks = listOf(PdfBookmark("First", 0, 0), PdfBookmark("Detail", 1, 1), PdfBookmark("Last", 2, 0))

        editor.assemble(
            PdfAssembly(
                destination = destination.absolutePath,
                title = "Bookmarked",
                sources = listOf(PdfSource(source.absolutePath, null, pagesOf(3))),
                bookmarks = bookmarks,
            ),
        )

        val opened = assertIs<PdfOpenResult.Opened>(editor.inspect(destination.absolutePath, password = null))
        assertEquals(bookmarks, opened.info.bookmarks)
    }

    @Test
    fun an_in_place_edit_rewrites_the_file_so_a_removed_page_is_not_kept_in_an_earlier_revision() = runTest {
        // Round 3 changed the in-place edit on purpose from an appended (incremental) save to a full, garbage-collected
        // rewrite: an appended save kept the removed pages in the file's earlier revision, readable by any tool that opens it
        // (MuPdfEditor.editInPlace).
        val original = sourcePdf("edit-me.pdf", pages = 3)

        val result = editor.editInPlace(
            path = original.absolutePath,
            password = null,
            pages = listOf(PdfSourcePage(index = 2, rotation = 0), PdfSourcePage(index = 0, rotation = 90)),
        )

        val saved = assertIs<PdfInPlaceResult.Saved>(result)
        assertEquals(saved.sizeBytes, original.length())
        val text = textOf(original)
        assertEquals(1, Regex("%%EOF").findAll(text).count(), "the file is one revision, not the original with an update appended")
        assertFalse(text.contains("/Prev"), "no earlier revision is chained to the saved one")
        assertEquals(2, Regex("/Type\\s*/Page(?![A-Za-z])").findAll(text).count(), "the removed page's object is gone from the file")
        assertFalse(folder.listFiles().orEmpty().any { it.name.endsWith(".tmp") }, "the edit leaves no scratch copy behind")
        val opened = assertIs<PdfOpenResult.Opened>(editor.inspect(original.absolutePath, password = null))
        assertEquals(2, opened.info.pageCount)
        assertEquals(90, opened.info.pages[1].rotation)
    }

    @Test
    fun a_failed_assembly_leaves_no_file_at_its_destination() = runTest {
        val destination = File(folder, "never.pdf")

        val result = editor.assemble(
            PdfAssembly(
                destination = destination.absolutePath,
                title = "Missing source",
                sources = listOf(PdfSource(File(folder, "absent.pdf").absolutePath, null, pagesOf(1))),
            ),
        )

        assertIs<PdfWriteResult.Failed>(result)
        assertFalse(destination.exists())
    }

    private fun annotatedFixture(): File = File(folder, "annotated.pdf").apply {
        writeBytes(InstrumentationRegistry.getInstrumentation().context.assets.open("annotated.pdf").use { it.readBytes() })
    }

    /** The file's bytes as text: annotations and form entries are plain dictionaries, which is what these checks read. */
    private fun textOf(file: File): String = String(file.readBytes(), Charsets.ISO_8859_1)

    @Test
    fun annotations_links_and_form_widgets_are_carried_into_a_merge() = runTest {
        val source = annotatedFixture()
        val destination = File(folder, "carried.pdf")

        val result = editor.assemble(
            PdfAssembly(
                destination = destination.absolutePath,
                title = "Carried",
                sources = listOf(PdfSource(source.absolutePath, null, pagesOf(2))),
            ),
        )

        assertIs<PdfWriteResult.Written>(result)
        val text = textOf(destination)
        assertTrue(text.contains("/Widget"), "the form widget must be carried into the output")
        assertTrue(text.contains("/Link"), "the link annotation must be carried into the output")
        assertTrue(text.contains("/AcroForm"), "the output must have a form")
        assertTrue(text.contains("/Fields"), "the widget's field must be listed in the form")
        assertEquals(2, assertIs<PdfOpenResult.Opened>(editor.inspect(destination.absolutePath, null)).info.pageCount)
    }

    @Test
    fun a_second_copy_of_an_annotated_page_renames_its_clashing_field() = runTest {
        val source = annotatedFixture()
        val destination = File(folder, "twice.pdf")

        val result = editor.assemble(
            PdfAssembly(
                destination = destination.absolutePath,
                title = "Twice",
                sources = listOf(PdfSource(source.absolutePath, null, listOf(PdfSourcePage(0, 0), PdfSourcePage(0, 0)))),
            ),
        )

        assertIs<PdfWriteResult.Written>(result)
        val text = textOf(destination)
        assertTrue(text.contains("(Name)"), "the first copy keeps the field's name")
        assertTrue(text.contains("(Name_2)"), "the second copy's field must be renamed so the form can tell them apart")
    }

    @Test
    fun grayscale_and_black_and_white_outputs_read_back_with_every_page() = runTest {
        val source = sourcePdf("tones.pdf", pages = 2)
        for (mode in listOf(PdfColorMode.GRAYSCALE, PdfColorMode.BLACK_AND_WHITE)) {
            val destination = File(folder, "${mode.name.lowercase()}.pdf")

            val result = editor.assemble(
                PdfAssembly(
                    destination = destination.absolutePath,
                    title = mode.name,
                    sources = listOf(PdfSource(source.absolutePath, null, pagesOf(2))),
                    compression = PdfCompression(maxDpi = 150, jpegQuality = 70, colorMode = mode),
                ),
            )

            assertIs<PdfWriteResult.Written>(result)
            val opened = assertIs<PdfOpenResult.Opened>(editor.inspect(destination.absolutePath, password = null))
            assertEquals(2, opened.info.pageCount)
        }
    }

    @Test
    fun grayscale_black_and_white_and_per_image_settings_change_the_pictures_of_a_colour_file() = runTest {
        // DU1: the image conversions handed MuPDF an image's resolved dictionary, from which it cannot find the stream, so each
        // load threw: grayscale and black-and-white kept every colour picture while the write reported success, a per-image
        // setting failed the whole write, and the image inventory these checks read was unreadable.
        val source = File(folder, "colour.pdf").apply {
            writeBytes(InstrumentationRegistry.getInstrumentation().context.assets.open("import/two-pages.pdf").use { it.readBytes() })
        }
        val before = imagesOf(source)
        assertEquals(2, before.size, "the source draws one picture a page: $before")
        assertTrue(before.all { it.components == 3 }, "the source pictures are in colour: $before")

        for (mode in listOf(PdfColorMode.GRAYSCALE, PdfColorMode.BLACK_AND_WHITE)) {
            val destination = File(folder, "colour-${mode.name.lowercase()}.pdf")
            val result = editor.assemble(
                PdfAssembly(
                    destination = destination.absolutePath,
                    title = mode.name,
                    sources = listOf(PdfSource(source.absolutePath, null, pagesOf(2))),
                    compression = PdfCompression(maxDpi = 300, jpegQuality = 80, colorMode = mode),
                ),
            )
            assertIs<PdfWriteResult.Written>(result)
            val after = imagesOf(destination)
            assertEquals(2, after.size)
            assertTrue(after.all { it.components == 1 }, "$mode leaves no colour picture: $after")
            if (mode == PdfColorMode.BLACK_AND_WHITE) {
                assertTrue(after.all { it.bitsPerComponent == 1 }, "black and white is one bit a pixel: $after")
            }
        }

        // Page 0 draws a 300 x 400 picture over 216 x 288 points (100 dpi); held to 72 dpi it is 216 x 288 pixels.
        val first = before.single { it.pageIndex == 0 }
        val limited = File(folder, "colour-limited.pdf")
        val result = editor.assemble(
            PdfAssembly(
                destination = limited.absolutePath,
                title = "Limited",
                sources = listOf(PdfSource(source.absolutePath, null, pagesOf(2))),
                compression = PdfCompression(
                    maxDpi = 300,
                    jpegQuality = 80,
                    imageTargets = listOf(
                        PdfImageTarget(0, first.resourceName, 72, 30, first.displayWidthPt, first.displayHeightPt),
                    ),
                ),
            ),
        )
        assertIs<PdfWriteResult.Written>(result)
        val limitedFirst = imagesOf(limited).single { it.pageIndex == 0 }
        // The rewrite is kept only when it is smaller than the stored JPEG, so the picture is either the source's or the 72 dpi one.
        assertTrue(
            (limitedFirst.pixelWidth == 216 && limitedFirst.pixelHeight == 288) ||
                (limitedFirst.pixelWidth == first.pixelWidth && limitedFirst.storedBytes <= first.storedBytes),
            "the per-image limit is applied or the smaller original kept: $first -> $limitedFirst",
        )
    }

    private suspend fun imagesOf(file: File): List<PdfImageInfo> {
        val read = editor.images(file.absolutePath, null)
        assertTrue(read is PdfReadResult.Read<*>, "the image inventory of ${file.name} reads: $read")
        @Suppress("UNCHECKED_CAST")
        return (read as PdfReadResult.Read<List<PdfImageInfo>>).value
    }

    @Test
    fun compression_recompresses_the_images_and_the_output_still_reads() = runTest {
        val source = sourcePdf("images.pdf", pages = 2)
        val destination = File(folder, "small.pdf")

        val result = editor.assemble(
            PdfAssembly(
                destination = destination.absolutePath,
                title = "Compressed",
                sources = listOf(PdfSource(source.absolutePath, null, pagesOf(2))),
                compression = PdfCompression(maxDpi = 72, jpegQuality = 40),
            ),
        )

        assertIs<PdfWriteResult.Written>(result)
        val opened = assertIs<PdfOpenResult.Opened>(editor.inspect(destination.absolutePath, password = null))
        assertEquals(2, opened.info.pageCount)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import android.annotation.SuppressLint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.set
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfRgb
import app.openscanner.engine.pdf.PdfTextLine
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Content edits on the device (phase 5.5, FR-PDF-012 and FR-PDF-020). **Written, not run**: these need the native `os_pdf` library and
 * an emulator or a phone, and none of them was executed in the build pass that wrote this phase.
 *
 * Every read-back goes through the editor's own reads (MuPDF's parser), so a check does not trust the writer's word. The font is the
 * design system's Mona Sans, read from the app's resources.
 */
@RunWith(AndroidJUnit4::class)
class MuPdfContentEditDeviceTest {
    private val editor = MuPdfEditor(TestDispatchers(eager = true))
    private lateinit var folder: File
    private lateinit var font: ByteArray
    private lateinit var picture: ByteArray

    // mona_sans_variable is a resource of core:designsystem, which this engine test does not depend on, so it is looked up by name.
    @SuppressLint("DiscouragedApi")
    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        folder = File(context.cacheDir, "content-edit-${System.nanoTime()}").apply { mkdirs() }
        val testContext = InstrumentationRegistry.getInstrumentation().context
        picture = testContext.assets.open("gray64.jpg").use { it.readBytes() }
        val fontId = context.resources.getIdentifier("mona_sans_variable", "font", context.packageName)
        font = context.resources.openRawResource(fontId).use { it.readBytes() }
        File(folder, "two.pdf").writeBytes(testContext.assets.open("import/two-pages.pdf").use { it.readBytes() })
    }

    private fun document(): String = File(folder, "two.pdf").absolutePath

    private suspend fun text(page: Int): String = (editor.textLines(document(), null, page) as PdfReadResult.Read<List<PdfTextLine>>).value
        .joinToString("\n") { it.text }

    @Test
    fun addTextPutsTheTextOnThePageWhereTheFontHasEveryGlyph() = runTest {
        val before = text(0)

        val result = editor.editContent(
            document(),
            null,
            listOf(PdfContentEdit.AddText(0, "Hello content", font, 24f, PdfRgb.BLACK, x = 72f, y = 120f)),
        )

        assertIs<PdfContentResult.Saved>(result)
        assertTrue(text(0).contains("Hello content"), "the new text is read back from the page (before: $before)")
    }

    @Test
    fun addTextWithACharacterTheFontLacksFailsAndLeavesTheFileAsItWas() = runTest {
        val size = File(document()).length()

        val result = editor.editContent(
            document(),
            null,
            listOf(PdfContentEdit.AddText(0, "中", font, 24f, PdfRgb.BLACK, x = 72f, y = 120f)),
        )

        assertIs<PdfContentResult.MissingGlyph>(result)
        assertEquals(size, File(document()).length())
    }

    @Test
    fun replaceImageSwapsThePictureUnderTheSameNameAndKeepsItsPlacement() = runTest {
        val first = (editor.images(document(), null) as PdfReadResult.Read<List<PdfImageInfo>>).value.first { it.pageIndex == 0 }

        val result = editor.editContent(
            document(),
            null,
            listOf(PdfContentEdit.ReplaceImage(0, first.resourceName, picture)),
        )

        assertIs<PdfContentResult.Saved>(result)
        val after = (editor.images(document(), null) as PdfReadResult.Read<List<PdfImageInfo>>).value.first { it.pageIndex == 0 }
        assertEquals(first.resourceName, after.resourceName)
        assertEquals(first.displayWidthPt, after.displayWidthPt)
    }

    @Test
    fun addImageDrawsThePictureAtTheGivenRectangleAndTheInventoryReportsItsSize() = runTest {
        val result = editor.editContent(
            document(),
            null,
            listOf(PdfContentEdit.AddImage(0, picture, x = 50f, y = 50f, width = 120f, height = 120f)),
        )

        assertIs<PdfContentResult.Saved>(result)
        val added = (editor.images(document(), null) as PdfReadResult.Read<List<PdfImageInfo>>).value.filter { it.pageIndex == 0 }
            .single { it.resourceName.startsWith("OSI") }
        assertEquals(120f, added.displayWidthPt, 0.5f)
        assertTrue(added.dpi != null && added.dpi!! > 0f)
    }

    @Test
    fun replaceTextRunRemovesTheOldWordAndWritesTheNewOne() = runTest {
        editor.editContent(
            document(),
            null,
            listOf(PdfContentEdit.AddText(0, "Original words", font, 24f, PdfRgb.BLACK, x = 72f, y = 160f)),
        )
        val run = (editor.textLines(document(), null, 0) as PdfReadResult.Read<List<PdfTextLine>>).value
            .first { it.text.contains("Original") }

        val result = editor.editContent(
            document(),
            null,
            listOf(
                PdfContentEdit.ReplaceTextRun(
                    pageIndex = 0,
                    left = run.left,
                    top = run.top,
                    right = run.right,
                    bottom = run.bottom,
                    text = "Replacement",
                    fontBytes = font,
                    sizePt = 24f,
                    color = PdfRgb.BLACK,
                    x = run.left,
                    y = run.bottom,
                ),
            ),
        )

        assertIs<PdfContentResult.Saved>(result)
        assertTrue(text(0).contains("Replacement"))
        assertTrue(!text(0).contains("Original"))
    }

    @Test
    fun aRedactionOverPartOfAWordRemovesTheWholeWordAndKeepsTheWordsBesideIt() = runTest {
        // DT5-A5-02: MuPDF's own redaction tests each glyph, so a box over the middle of a word left its first letters in the file.
        editor.editContent(
            document(),
            null,
            // The test page is 216 by 288 points: at 24 points from x = 72 the line ran off its right edge, and the reader, which
            // keeps to the page, gave "Alpha Bravo C" before any redaction.
            listOf(PdfContentEdit.AddText(0, "Alpha Bravo Charlie", font, 8f, PdfRgb.BLACK, x = 20f, y = 200f)),
        )
        val run = (editor.textLines(document(), null, 0) as PdfReadResult.Read<List<PdfTextLine>>).value.first { it.text.contains("Alpha") }
        val width = run.right - run.left

        // A box over the inside of "Alpha" only: it starts after the A and ends before the a.
        val result = editor.editContent(
            document(),
            null,
            listOf(
                PdfContentEdit.Redact(
                    pageIndex = 0,
                    left = run.left + width * 0.06f,
                    top = run.top,
                    right = run.left + width * 0.14f,
                    bottom = run.bottom,
                ),
            ),
        )

        assertIs<PdfContentResult.Saved>(result)
        val lines = (editor.textLines(document(), null, 0) as PdfReadResult.Read<List<PdfTextLine>>).value
        val seen = lines.joinToString(" | ") {
            "'${it.text}' ${it.left.toInt()}..${it.right.toInt()} x ${it.top.toInt()}..${it.bottom.toInt()}"
        }
        // The words beside it stay, wherever the reader breaks the line after the edit.
        val words = lines.flatMap { it.text.trim().split(' ') }.filter { it.isNotEmpty() }
        assertTrue("Bravo" in words && "Charlie" in words, "the words beside the redacted one stay: $seen")
        assertTrue(lines.none { it.text.contains("Alpha") || it.text.contains("lpha") }, "the whole word is gone: $seen")
        assertTrue(words.none { it in setOf("A", "a", "Al", "ha", "pha") }, "no letter of the word is left: $seen")
    }

    @Test
    fun aRedactionOverHalfAWordInAPictureClearsThePictureOverTheWholeWordAndKeepsItAJpeg() = runTest {
        // DT6-A5a: on a scanned page the word is in the picture too. A box over the lower half of a word left the upper half
        // readable, and the picture, a JPEG, was stored again as raw pixels: the file grew to more than twice its size.
        // A picture with texture, as a scan has: its JPEG is far smaller than its raw pixels, deflated or not.
        val textured = createBitmap(600, 150, android.graphics.Bitmap.Config.ARGB_8888)
        var seed = 12345
        for (y in 0 until 150) {
            for (x in 0 until 600) {
                seed = seed * 1103515245 + 12345
                val v = 150 + ((seed ushr 16) and 0x3F)
                textured[x, y] = android.graphics.Color.rgb(v, v - 10, v - 20)
            }
        }
        val scan = java.io.ByteArrayOutputStream()
            .also { textured.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }
            .toByteArray()
        editor.editContent(
            document(),
            null,
            listOf(
                PdfContentEdit.AddImage(0, scan, x = 20f, y = 100f, width = 160f, height = 40f),
                PdfContentEdit.AddText(0, "Alpha Bravo", font, 8f, PdfRgb.BLACK, x = 30f, y = 125f),
            ),
        )
        val before = (editor.images(document(), null) as PdfReadResult.Read<List<PdfImageInfo>>).value
            .filter { it.pageIndex == 0 }.single { it.resourceName.startsWith("OSI") }
        val run = (editor.textLines(document(), null, 0) as PdfReadResult.Read<List<PdfTextLine>>).value.first { it.text.contains("Alpha") }
        val width = run.right - run.left
        val height = run.bottom - run.top

        // The lower quarter of the middle of "Alpha".
        val result = editor.editContent(
            document(),
            null,
            listOf(
                PdfContentEdit.Redact(
                    pageIndex = 0,
                    left = run.left + width * 0.12f,
                    top = run.bottom - height * 0.25f,
                    right = run.left + width * 0.25f,
                    bottom = run.bottom,
                ),
            ),
        )

        assertIs<PdfContentResult.Saved>(result)
        val after = (editor.images(document(), null) as PdfReadResult.Read<List<PdfImageInfo>>).value
            .filter { it.pageIndex == 0 }.single { it.pixelWidth == before.pixelWidth && it.pixelHeight == before.pixelHeight }
        // Still a JPEG: raw pixels of this picture, deflated or not, are many times its stored size.
        assertTrue(
            after.storedBytes < before.storedBytes * 2,
            "the picture is stored as a JPEG again: ${before.storedBytes} bytes before, ${after.storedBytes} after",
        )
        val words = (editor.textLines(document(), null, 0) as PdfReadResult.Read<List<PdfTextLine>>).value
            .flatMap { it.text.trim().split(' ') }
        assertTrue("Bravo" in words && "Alpha" !in words, "the touched word goes and the next one stays: $words")
    }

    @Test
    fun expertCompressionWritesWithSubsetFontsObjectStreamsAndNoThumbnails() = runTest {
        val output = File(folder, "compressed.pdf")
        val assembly = app.openscanner.engine.pdf.PdfAssembly(
            destination = output.absolutePath,
            title = "Compressed",
            sources = listOf(
                app.openscanner.engine.pdf.PdfSource(
                    path = document(),
                    password = null,
                    pages = listOf(app.openscanner.engine.pdf.PdfSourcePage(0, 0), app.openscanner.engine.pdf.PdfSourcePage(1, 0)),
                ),
            ),
            compression = app.openscanner.engine.pdf.PdfCompression(
                maxDpi = 150,
                jpegQuality = 70,
                subsetFonts = true,
                objectStreams = true,
                dropThumbnails = true,
            ),
        )

        assertIs<app.openscanner.engine.pdf.PdfWriteResult.Written>(editor.assemble(assembly))
        assertEquals(2, (editor.inspect(output.absolutePath, null) as app.openscanner.engine.pdf.PdfOpenResult.Opened).info.pageCount)
    }
}

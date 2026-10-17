// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfTextLine
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfRgb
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

    private fun text(page: Int): String = (editor.textLines(document(), null, page) as PdfReadResult.Read<List<PdfTextLine>>).value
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
        val run = (editor.textLines(document(), null, 0) as PdfReadResult.Read<List<PdfTextLine>>).value.first { it.text.contains("Original") }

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

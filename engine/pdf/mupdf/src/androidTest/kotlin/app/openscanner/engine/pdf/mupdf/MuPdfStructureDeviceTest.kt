// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.edit.PdfEditor
import app.openscanner.engine.pdf.structure.OutlineEntry
import app.openscanner.engine.pdf.structure.PageLabelRange
import app.openscanner.engine.pdf.structure.PageLabelStyle
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfLinkTarget
import app.openscanner.engine.pdf.viewer.PdfSource
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The PDF structure editor, on the device, against the real MuPDF reader (M3 5.2). NOT RUN in the implementation pass: no emulator
 * or phone was available, so these tests are written and unexecuted. They read every result back through [MuPdfEngine], the reader
 * the viewer uses, rather than through the editor's own view of the file.
 *
 * The fixture is the two-page import PDF in this module's test assets.
 */
@RunWith(AndroidJUnit4::class)
class MuPdfStructureDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val dispatchers = TestDispatchers(eager = true)
    private val reader = MuPdfEngine(dispatchers)
    private val editEngine = MuPdfEditEngine(dispatchers)

    /** A fresh copy of the two-page fixture, as the editor is always given: never the original. */
    private fun copyOfFixture(name: String): File {
        val target = File(context.cacheDir, name)
        context.assets.open("import/two-pages.pdf").use { input -> target.outputStream().use { input.copyTo(it) } }
        return target
    }

    private suspend fun <T> reading(file: File, block: suspend (PdfDocument) -> T): T {
        val document = reader.open(PdfSource.FilePath(file))
        try {
            return block(document)
        } finally {
            document.close()
        }
    }

    @Test
    fun a_text_layer_added_to_an_imported_pdf_is_extractable_and_the_original_bytes_are_kept_as_a_prefix() = runTest {
        val file = copyOfFixture("searchable-copy.pdf")
        val original = file.readBytes()
        val size = reading(file) { it.pageSize(0) }
        val editor: PdfEditor = editEngine.open(file)
        try {
            editor.addTextLayer(0, listOf(PdfWord("Searchable", 0.1f, 0.1f, 0.5f, 0.12f)), size)
            editor.saveIncrementally()
        } finally {
            editor.close()
        }

        val saved = file.readBytes()
        assertTrue(saved.size > original.size)
        assertTrue(saved.copyOfRange(0, original.size).contentEquals(original), "an incremental save appends; it keeps the bytes")
        val text = reading(file) { document -> document.pageText(0).codePoints.map { it.toChar() }.joinToString("") }
        assertTrue(text.contains("Searchable"), "the layer is extractable as the words it was given: $text")
    }

    @Test
    fun a_written_outline_is_read_back_with_its_titles_pages_and_depths() = runTest {
        val file = copyOfFixture("outline-copy.pdf")
        val written = listOf(
            OutlineEntry("Part A", 0, 0),
            OutlineEntry("Section A1", 0, 1),
            OutlineEntry("Part B", 1, 0),
        )
        val editor = editEngine.open(file)
        try {
            editor.replaceOutline(written)
            editor.saveIncrementally()
        } finally {
            editor.close()
        }

        val read = reading(file) { document -> document.outline() }

        assertEquals(written.map { it.title }, read.map { it.title })
        assertEquals(written.map { it.depth }, read.map { it.depth })
        assertEquals(written.map { it.pageIndex }, read.map { (it.target as PdfLinkTarget.Page).index })
    }

    @Test
    fun written_page_labels_are_read_back_by_the_editor_and_by_the_reader() = runTest {
        val file = copyOfFixture("labels-copy.pdf")
        val written = listOf(
            PageLabelRange(0, PageLabelStyle.ROMAN_LOWER),
            PageLabelRange(1, PageLabelStyle.DECIMAL, prefix = "p", firstNumber = 1),
        )
        val editor = editEngine.open(file)
        try {
            editor.replacePageLabels(written)
            editor.saveIncrementally()
        } finally {
            editor.close()
        }

        val reopened = editEngine.open(file)
        try {
            assertEquals(written, reopened.pageLabelRanges())
        } finally {
            reopened.close()
        }
        val labels = reading(file) { document -> listOf(document.pageLabel(0), document.pageLabel(1)) }
        assertEquals(listOf("i", "p1"), labels)
    }

    @Test
    fun the_editor_reads_no_page_labels_from_a_document_that_has_none() = runTest {
        val file = copyOfFixture("no-labels-copy.pdf")
        val editor = editEngine.open(file)
        try {
            assertTrue(editor.pageLabelRanges().isEmpty())
        } finally {
            editor.close()
        }
    }
}

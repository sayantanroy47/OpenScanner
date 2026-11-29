// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.form.FormRadioOption
import app.openscanner.engine.pdf.mupdf.NativePdfAnnotator
import app.openscanner.engine.pdf.mupdf.NativePdfReader
import app.openscanner.engine.pdf.mupdf.NativePdfStructure
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSource
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/**
 * The native memory sweep after D5-009 (audit3 M2): one ink stroke in Annotate aborted the app, because the stroke's copies were
 * freed twice and Android's allocator (Scudo) aborts on any double free. Host tests never load `libos_pdf`, so they could not see
 * it; these run the native paths the sweep changed on a device, where a double free, a double drop or a read past an array ends
 * the process instead of failing an assertion. Each test passes by not crashing as much as by what it asserts.
 */
@RunWith(AndroidJUnit4::class)
class NativeMemoryDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** A one-page PDF with a correct cross-reference table, as the annotation round-trip test writes it. */
    private fun blankPdf(): ByteArray {
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << >> >>",
            "<< /Length 0 >>\nstream\n\nendstream",
        )
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.7\n".toByteArray(Charsets.US_ASCII))
        val offsets = ArrayList<Int>()
        objects.forEachIndexed { index, body ->
            offsets += out.size()
            out.write("${index + 1} 0 obj\n$body\nendobj\n".toByteArray(Charsets.US_ASCII))
        }
        val xref = out.size()
        val table = StringBuilder("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { table.append(String.format(Locale.ROOT, "%010d 00000 n \n", it)) }
        table.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        out.write(table.toString().toByteArray(Charsets.US_ASCII))
        return out.toByteArray()
    }

    private fun stroke(x: Float, y: Float, points: Int): List<PdfPoint> = List(points) { PdfPoint(x + it * 3f, y + (it % 5) * 2f) }

    /** D5-009: many ink strokes, written and rewritten, each through `apply`; the old double free aborted on the first. */
    @Test
    fun ink_strokes_are_written_and_rewritten_without_a_double_free() = runBlocking {
        val file = File(context.cacheDir, "native-memory-ink.pdf")
        file.writeBytes(blankPdf())
        val actor = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val document = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        repeat(INK_ROUNDS) { round ->
            val y = 100f + round * 10f
            val ink = PdfAnnotation(
                0, 0, AnnotationKind.INK, PdfRect(90f, y - 5f, 300f, y + 20f), PdfColor(0.1f, 0.1f, 0.1f), borderWidth = 2f,
                strokes = listOf(stroke(100f, y, 12), stroke(150f, y + 4f, 30)),
            )
            val written = document.add(ink)
            assertTrue("the ink is rewritten", document.update(written.copy(strokes = listOf(stroke(110f, y, 40)))))
        }
        assertTrue(document.save())
        document.close()

        val reopened = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        assertEquals(INK_ROUNDS, reopened.annotations(0).count { it.kind == AnnotationKind.INK })
        reopened.close()
        actor.close()
    }

    /**
     * M2-002: stroke counts that sum to the points but are not each within them (a negative one, or one past the end) are refused
     * rather than handed to MuPDF, which would read past the points for the stroke that claims too many. The document stays usable.
     */
    @Test
    fun ink_stroke_counts_that_do_not_fit_the_points_are_refused() {
        val file = File(context.cacheDir, "native-memory-strokes.pdf")
        file.writeBytes(blankPdf())
        val handle = NativePdfReader.open(file.absolutePath)
        try {
            assertTrue(NativePdfReader.isOpen(handle))
            val id = NativePdfAnnotator.create(handle, 0, AnnotationKind.INK.pdfType)
            assertNotEquals(0, id)
            val points = FloatArray(2 * 4) { 100f + it }
            fun write(strokes: IntArray) = NativePdfAnnotator.apply(
                handle, 0, id, AnnotationKind.INK.pdfType, floatArrayOf(90f, 90f, 120f, 120f), floatArrayOf(0f, 0f, 0f), 1f, 1f,
                FloatArray(0), ByteArray(0), FloatArray(0), points, strokes, 0, 0f, ByteArray(0),
            )
            // Both sum to the four points, which was all the old check asked.
            assertFalse("a negative count is refused", write(intArrayOf(8, -4)))
            assertFalse("a count past the points is refused", write(intArrayOf(5, -1)))
            assertFalse("counts short of the points are refused", write(intArrayOf(1, 1)))
            assertTrue("counts that fit are written", write(intArrayOf(1, 3)))
            assertEquals(1, NativePdfAnnotator.annotations(handle, 0).size / ANNOT_STRIDE)
        } finally {
            NativePdfReader.close(handle)
        }
    }

    /** M2-001: the references pdf_create_annot hands back are now dropped; a wrong drop would abort here, not leak. */
    @Test
    fun annotations_and_form_widgets_are_made_and_removed_many_times() = runBlocking {
        val file = File(context.cacheDir, "native-memory-create.pdf")
        file.writeBytes(blankPdf())
        val actor = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val document = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        repeat(CREATE_ROUNDS) {
            val note = document.add(
                PdfAnnotation(0, 0, AnnotationKind.NOTE, PdfRect(50f, 60f, 74f, 84f), PdfColor(0.9f, 0.6f, 0.1f), contents = "n"),
            )
            assertTrue(document.remove(0, note.id))
        }
        val group = document.createRadioGroup(
            0, "choice", "", 0,
            List(3) { FormRadioOption(PdfRect(100f + it * 40f, 600f, 120f + it * 40f, 620f), "Option$it") },
        )
        assertNotEquals("the radio group is made", 0, group)
        assertTrue("its options are on the page", document.fields(0).size >= 3)
        assertTrue(document.save())
        document.close()
        actor.close()
    }

    /** M2-011: an editor whose file did not open refuses its writes instead of handing MuPDF a null document. */
    @Test
    fun a_structure_editor_without_a_document_refuses_its_writes() {
        val file = File(context.cacheDir, "native-memory-not-a-pdf.pdf")
        file.writeBytes("not a PDF".toByteArray(Charsets.US_ASCII))
        val handle = NativePdfStructure.open(file.absolutePath)
        assertNotEquals(0L, handle)
        try {
            assertEquals(-1, NativePdfStructure.pageCount(handle))
            assertEquals(-1, NativePdfStructure.saveIncremental(handle))
            assertEquals(0, NativePdfStructure.readPageLabels(handle).size)
        } finally {
            NativePdfStructure.close(handle)
        }
    }

    private companion object {
        const val INK_ROUNDS = 25
        const val CREATE_ROUNDS = 50

        /** The number of values per annotation in NativePdfAnnotator.annotations (ANNOT_STRIDE in mupdf_annot_jni.c). */
        const val ANNOT_STRIDE = 26
    }
}

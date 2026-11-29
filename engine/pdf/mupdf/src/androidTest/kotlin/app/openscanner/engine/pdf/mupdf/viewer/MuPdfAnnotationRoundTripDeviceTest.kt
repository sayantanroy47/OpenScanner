// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.PdfImage
import app.openscanner.engine.pdf.annot.PdfLineEnding
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.annot.PdfQuad
import app.openscanner.engine.pdf.viewer.PdfRect
import app.openscanner.engine.pdf.viewer.PdfSource
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * The round trip of every annotation the app writes (M3 3.3, FR-ANN-006): each kind is written through MuPDF, saved incrementally,
 * and read back by a fresh open of the same file. The type, rectangle, colour and contents survive, and the file's original bytes
 * are still its first bytes.
 *
 * Device-only (MuPDF runs only with the native library): written but not run in the host pass. The corpus the requirement names
 * (Acrobat, pdf.js, Preview) is checked by hand on the reference devices; this test is the MuPDF half of it.
 */
@RunWith(AndroidJUnit4::class)
class MuPdfAnnotationRoundTripDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** A one-page PDF with a correct cross-reference table: MuPDF refuses incremental writes to a repaired file. */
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

    private fun quad(left: Float, top: Float, right: Float, bottom: Float) =
        PdfQuad(PdfPoint(left, top), PdfPoint(right, top), PdfPoint(left, bottom), PdfPoint(right, bottom))

    /** One annotation of every kind the app writes, on page 0. */
    private fun everyKind(): List<PdfAnnotation> = listOf(
        PdfAnnotation(0, 0, AnnotationKind.NOTE, PdfRect(50f, 60f, 74f, 84f), PdfColor(0.9f, 0.6f, 0.1f), contents = "Ask Maya"),
        PdfAnnotation(
            0, 0, AnnotationKind.FREE_TEXT, PdfRect(100f, 100f, 300f, 150f), PdfColor(0.1f, 0.2f, 0.8f), contents = "Total: 42",
            fontSize = 14f,
        ),
        PdfAnnotation(0, 0, AnnotationKind.RECTANGLE, PdfRect(100f, 200f, 260f, 280f), PdfColor(0.8f, 0.1f, 0.1f), borderWidth = 2f),
        PdfAnnotation(
            0, 0, AnnotationKind.ELLIPSE, PdfRect(300f, 200f, 400f, 260f), PdfColor(0.1f, 0.5f, 0.2f), borderWidth = 3f,
            fill = PdfColor(0.9f, 1f, 0.9f),
        ),
        PdfAnnotation(
            0, 0, AnnotationKind.LINE, PdfRect(100f, 300f, 300f, 340f), PdfColor(0f, 0f, 0f), borderWidth = 1.5f,
            vertices = listOf(PdfPoint(110f, 310f), PdfPoint(290f, 330f)), lineEnding = PdfLineEnding.OPEN_ARROW,
        ),
        PdfAnnotation(
            0, 0, AnnotationKind.HIGHLIGHT, PdfRect(100f, 400f, 300f, 412f), PdfColor(1f, 0.85f, 0.2f), opacity = 0.4f,
            quads = listOf(quad(100f, 400f, 300f, 412f)),
        ),
        PdfAnnotation(
            0, 0, AnnotationKind.UNDERLINE, PdfRect(100f, 420f, 300f, 432f), PdfColor(0.1f, 0.3f, 0.9f),
            quads = listOf(quad(100f, 420f, 300f, 432f)),
        ),
        PdfAnnotation(
            0, 0, AnnotationKind.STRIKE_OUT, PdfRect(100f, 440f, 300f, 452f), PdfColor(0.9f, 0.1f, 0.1f),
            quads = listOf(quad(100f, 440f, 300f, 452f)),
        ),
        PdfAnnotation(
            0, 0, AnnotationKind.SQUIGGLY, PdfRect(100f, 460f, 300f, 472f), PdfColor(0.2f, 0.7f, 0.2f),
            quads = listOf(quad(100f, 460f, 300f, 472f)),
        ),
        PdfAnnotation(
            0, 0, AnnotationKind.INK, PdfRect(100f, 500f, 200f, 560f), PdfColor(0.2f, 0.2f, 0.2f), borderWidth = 2f,
            strokes = listOf(listOf(PdfPoint(110f, 510f), PdfPoint(150f, 550f), PdfPoint(190f, 515f))),
        ),
    )

    private fun assertClose(expected: Float, actual: Float, what: String) {
        assertTrue("$what: expected $expected but was $actual", abs(expected - actual) < TOLERANCE)
    }

    private fun assertSameRect(expected: PdfRect, actual: PdfRect, what: String) {
        assertClose(expected.left, actual.left, "$what left")
        assertClose(expected.top, actual.top, "$what top")
        assertClose(expected.right, actual.right, "$what right")
        assertClose(expected.bottom, actual.bottom, "$what bottom")
    }

    @Test
    fun every_kind_survives_an_incremental_save_and_a_fresh_open() = runBlocking {
        val file = File(context.cacheDir, "annotation-round-trip.pdf")
        file.writeBytes(blankPdf())
        val original = file.readBytes()
        val actor = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

        val document = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val written = everyKind().map { document.add(it) }
        // What the open document holds before the save: the save and the fresh open must not move any of it.
        val stated = document.annotations(0)
        assertEquals("every annotation is on the page before the save", written.size, stated.size)
        assertTrue("the document has changes to save", document.hasUnsavedChanges())
        assertTrue("the save wrote something", document.save())
        document.close()

        val saved = file.readBytes()
        assertTrue("the saved file is longer than the original", saved.size > original.size)
        assertTrue(
            "the original bytes are still the start of the file",
            saved.copyOfRange(0, original.size).contentEquals(original),
        )

        val reopened = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val back = reopened.annotations(0)
        assertEquals("every annotation comes back", written.size, back.size)
        written.indices.forEach { i ->
            val expected = written[i]
            val actual = back[i]
            assertEquals("kind of ${expected.kind}", expected.kind, actual.kind)
            assertEquals("id of ${expected.kind} is the object number it was written under", expected.id, actual.id)
            assertSameRect(stated[i].rect, actual.rect, "${expected.kind} as the open document held it")
            StoredAnnotationRect.requested(expected)?.let { assertSameRect(it, actual.rect, "${expected.kind} as it was asked for") }
            assertClose(expected.color.red, actual.color.red, "${expected.kind} red")
            assertClose(expected.color.green, actual.color.green, "${expected.kind} green")
            assertClose(expected.color.blue, actual.color.blue, "${expected.kind} blue")
            assertEquals("contents of ${expected.kind}", expected.contents, actual.contents)
        }
        reopened.close()
        actor.close()
    }

    @Test
    fun the_quads_of_a_text_markup_survive_the_round_trip() = runBlocking {
        val file = File(context.cacheDir, "annotation-markup.pdf")
        file.writeBytes(blankPdf())
        val actor = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val document = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        document.add(everyKind().first { it.kind == AnnotationKind.HIGHLIGHT })
        document.save()
        document.close()

        val reopened = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val highlight = reopened.annotations(0).single { it.kind == AnnotationKind.HIGHLIGHT }
        assertEquals(1, highlight.quads.size)
        assertClose(100f, highlight.quads.single().upperLeft.x, "quad left")
        assertClose(412f, highlight.quads.single().lowerLeft.y, "quad bottom")
        reopened.close()
        actor.close()
    }

    @Test
    fun a_removed_annotation_is_gone_after_a_save_and_the_original_bytes_are_still_there() = runBlocking {
        val file = File(context.cacheDir, "annotation-removed.pdf")
        file.writeBytes(blankPdf())
        val original = file.readBytes()
        val actor = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val document = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val note = document.add(everyKind().first { it.kind == AnnotationKind.NOTE })
        document.save()
        assertTrue(document.remove(0, note.id))
        document.save()
        document.close()

        val saved = file.readBytes()
        assertTrue(saved.copyOfRange(0, original.size).contentEquals(original))
        val reopened = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        assertTrue(reopened.annotations(0).none { it.kind == AnnotationKind.NOTE })
        reopened.close()
        actor.close()
    }

    @Test
    fun a_picture_stamp_survives_a_save_and_a_fresh_open_as_a_stamp() = runBlocking {
        val file = File(context.cacheDir, "annotation-stamp.pdf")
        file.writeBytes(blankPdf())
        val original = file.readBytes()
        val actor = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val jpeg = ByteArrayOutputStream().also { out ->
            createBitmap(64, 32, android.graphics.Bitmap.Config.ARGB_8888)
                .compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
        }.toByteArray()

        val document = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val stamp = document.add(
            PdfAnnotation(0, 0, AnnotationKind.STAMP, PdfRect(50f, 50f, 210f, 130f), image = PdfImage(jpeg, 2f)),
        )
        assertTrue("the picture is saved", document.save())
        document.close()

        val saved = file.readBytes()
        assertTrue("the original bytes are still the start of the file", saved.copyOfRange(0, original.size).contentEquals(original))
        val reopened = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val back = reopened.annotations(0).single { it.kind == AnnotationKind.STAMP }
        assertEquals("the stamp keeps its object number", stamp.id, back.id)
        assertClose(50f, back.rect.left, "stamp left")
        assertClose(130f, back.rect.bottom, "stamp bottom")
        reopened.close()
        actor.close()
    }

    private companion object {
        /** Points: MuPDF stores reals at single precision, so a round trip may move a value by a few thousandths. */
        const val TOLERANCE = 0.01f
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.engine.pdf.annot.AnnotationKind
import app.openscanner.engine.pdf.annot.PdfAnnotation
import app.openscanner.engine.pdf.annot.PdfAttachment
import app.openscanner.engine.pdf.annot.PdfColor
import app.openscanner.engine.pdf.annot.PdfLineEnding
import app.openscanner.engine.pdf.annot.PdfPoint
import app.openscanner.engine.pdf.annot.ReviewStatus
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
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * The review workflow through MuPDF (FR-ANN-007 to FR-ANN-013): every kind this phase adds is written, saved incrementally,
 * read back by a fresh open, and checked field by field. The type, rectangle, colour, contents, author, reply link (/IRT),
 * review state (/State), cloud, callout, line endings, link target, stamp name and voice file come back as they were written.
 *
 * Device-only and written but NOT run in this phase: no emulator and no phone were used. The orchestrator's device pass runs it.
 */
@RunWith(AndroidJUnit4::class)
class MuPdfReviewRoundTripDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /** A one-page PDF with a correct cross-reference table: MuPDF refuses incremental writes to a repaired file. */
    private fun blankPdf(): ByteArray {
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R 5 0 R] /Count 2 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << >> >>",
            "<< /Length 0 >>\nstream\n\nendstream",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << >> >>",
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
        offsets.forEach { table.append(String.format("%010d 00000 n \n", it)) }
        table.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        out.write(table.toString().toByteArray(Charsets.US_ASCII))
        return out.toByteArray()
    }

    private fun assertClose(expected: Float, actual: Float, what: String) {
        assertTrue("$what: expected $expected but was $actual", abs(expected - actual) < TOLERANCE)
    }

    private fun assertSameColour(expected: PdfColor, actual: PdfColor, what: String) {
        assertClose(expected.red, actual.red, "$what red")
        assertClose(expected.green, actual.green, "$what green")
        assertClose(expected.blue, actual.blue, "$what blue")
    }

    private fun assertSameRect(expected: PdfRect, actual: PdfRect, what: String) {
        assertClose(expected.left, actual.left, "$what left")
        assertClose(expected.top, actual.top, "$what top")
        assertClose(expected.right, actual.right, "$what right")
        assertClose(expected.bottom, actual.bottom, "$what bottom")
    }

    /** One annotation of every review kind, on page 0 (the link and the stamp are on page 0 too). */
    private fun reviewKinds(): List<PdfAnnotation> = listOf(
        PdfAnnotation(
            0, 0, AnnotationKind.RECTANGLE, PdfRect(40f, 40f, 160f, 110f), PdfColor(0.8f, 0.1f, 0.1f),
            borderWidth = 1.5f, cloudy = true, author = "Asha",
        ),
        PdfAnnotation(
            0, 0, AnnotationKind.ELLIPSE, PdfRect(200f, 40f, 300f, 100f), PdfColor(0.1f, 0.5f, 0.2f),
            borderWidth = 2f, cloudy = true,
        ),
        PdfAnnotation(
            0, 0, AnnotationKind.FREE_TEXT, PdfRect(340f, 60f, 520f, 100f), PdfColor(0.1f, 0.2f, 0.8f),
            contents = "Check the total", fontSize = 13f,
            callout = listOf(PdfPoint(330f, 150f), PdfPoint(300f, 200f)),
        ),
        PdfAnnotation(
            0, 0, AnnotationKind.LINE, PdfRect(100f, 300f, 300f, 340f), PdfColor(0f, 0f, 0f), borderWidth = 1.5f,
            vertices = listOf(PdfPoint(110f, 310f), PdfPoint(290f, 330f)),
            lineStart = PdfLineEnding.CIRCLE,
            lineEnding = PdfLineEnding.DIAMOND,
        ),
        PdfAnnotation(
            0, 0, AnnotationKind.LINK, PdfRect(100f, 360f, 260f, 380f),
            linkUri = "https://openscanner.app/review",
        ),
        PdfAnnotation(0, 0, AnnotationKind.LINK, PdfRect(100f, 390f, 260f, 410f), linkPage = 1),
        PdfAnnotation(
            0, 0, AnnotationKind.STAMP, PdfRect(400f, 400f, 540f, 440f), stampName = "Approved",
        ),
        PdfAnnotation(
            0, 0, AnnotationKind.FILE_ATTACHMENT, PdfRect(20f, 500f, 40f, 520f), PdfColor(0.2f, 0.2f, 0.2f),
            contents = "Voice comment", author = "Ben",
            attachment = PdfAttachment("comment.m4a", "audio/mp4", byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)),
        ),
    )

    @Test
    fun every_review_kind_survives_an_incremental_save_and_a_fresh_open() = runBlocking {
        val file = File(context.cacheDir, "review-round-trip.pdf")
        file.writeBytes(blankPdf())
        val original = file.readBytes()
        val actor = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

        val document = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val written = reviewKinds().map { document.add(it) }
        assertTrue("the save wrote something", document.save())
        document.close()

        val saved = file.readBytes()
        assertTrue(
            "the original bytes are still the start of the file",
            saved.copyOfRange(0, original.size).contentEquals(original),
        )

        val reopened = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val back = reopened.annotations(0)
        assertEquals("every review annotation comes back", written.size, back.size)
        written.zip(back).forEach { (expected, actual) ->
            val what = expected.kind.name
            assertEquals("kind of $what", expected.kind, actual.kind)
            assertEquals("id of $what is the object number it was written under", expected.id, actual.id)
            assertSameRect(expected.rect, actual.rect, what)
            assertSameColour(expected.color, actual.color, what)
            assertEquals("contents of $what", expected.contents, actual.contents)
            assertEquals("author of $what", expected.author, actual.author)
            assertEquals("cloud of $what", expected.cloudy, actual.cloudy)
            assertEquals("line start of $what", expected.lineStart, actual.lineStart)
            assertEquals("line end of $what", expected.lineEnding, actual.lineEnding)
            assertEquals("link URI of $what", expected.linkUri, actual.linkUri)
            assertEquals("link page of $what", expected.linkPage, actual.linkPage)
            assertEquals("stamp name of $what", expected.stampName, actual.stampName)
            assertEquals("callout of $what", expected.callout.size, actual.callout.size)
        }
        val freeText = back.single { it.kind == AnnotationKind.FREE_TEXT }
        assertEquals(2, freeText.callout.size)
        assertClose(330f, freeText.callout[0].x, "callout knee x")
        val attachment = back.single { it.kind == AnnotationKind.FILE_ATTACHMENT }
        assertEquals("comment.m4a", attachment.attachment?.name)
        assertEquals("audio/mp4", attachment.attachment?.mimeType)
        assertTrue(attachment.attachment?.bytes?.contentEquals(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)) == true)
        reopened.close()
        actor.close()
    }

    @Test
    fun a_reply_keeps_its_parent_and_its_review_state_after_an_incremental_save() = runBlocking {
        val file = File(context.cacheDir, "review-reply.pdf")
        file.writeBytes(blankPdf())
        val original = file.readBytes()
        val actor = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

        val document = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val note = document.add(PdfAnnotation(0, 0, AnnotationKind.NOTE, PdfRect(50f, 60f, 74f, 84f), contents = "Fix this"))
        assertTrue(document.save())
        val reply = document.add(
            PdfAnnotation(
                0, 0, AnnotationKind.NOTE, PdfRect(80f, 60f, 104f, 84f), contents = "Done",
                author = "Maya", inReplyTo = note.id, status = ReviewStatus.COMPLETED,
            ),
        )
        assertTrue(document.save())
        document.close()

        val saved = file.readBytes()
        assertTrue("the first save's bytes are still the start of the file", saved.copyOfRange(0, original.size).contentEquals(original))
        val reopened = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val back = reopened.annotations(0).single { it.id == reply.id }
        assertEquals("the reply names its parent", note.id, back.inReplyTo)
        assertEquals("the reply's review state is completed", ReviewStatus.COMPLETED, back.status)
        assertEquals("Maya", back.author)
        reopened.close()
        actor.close()
    }

    @Test
    fun a_review_state_changed_after_a_save_is_written_by_an_update() = runBlocking {
        val file = File(context.cacheDir, "review-state.pdf")
        file.writeBytes(blankPdf())
        val actor = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val document = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val note = document.add(PdfAnnotation(0, 0, AnnotationKind.NOTE, PdfRect(50f, 60f, 74f, 84f), contents = "Change"))
        assertTrue(document.save())
        assertTrue(document.update(note.copy(status = ReviewStatus.REJECTED)))
        assertTrue(document.save())
        document.close()

        val reopened = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        assertEquals(ReviewStatus.REJECTED, reopened.annotations(0).single { it.id == note.id }.status)
        reopened.close()
        actor.close()
    }

    @Test
    fun a_standard_stamp_is_written_by_its_name_and_comes_back_by_it() = runBlocking {
        val file = File(context.cacheDir, "review-standard-stamp.pdf")
        file.writeBytes(blankPdf())
        val actor = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val document = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val stamp = document.add(
            PdfAnnotation(0, 0, AnnotationKind.STAMP, PdfRect(50f, 50f, 210f, 110f), stampName = "Confidential"),
        )
        assertTrue(document.save())
        document.close()

        val reopened = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val back = reopened.annotations(0).single { it.id == stamp.id }
        assertEquals("Confidential", back.stampName)
        assertSameRect(stamp.rect, back.rect, "standard stamp")
        reopened.close()
        actor.close()
    }

    @Test
    fun a_link_to_a_page_jumps_to_that_page_after_a_fresh_open() = runBlocking {
        val file = File(context.cacheDir, "review-link-page.pdf")
        file.writeBytes(blankPdf())
        val actor = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val document = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val link = document.add(PdfAnnotation(0, 0, AnnotationKind.LINK, PdfRect(100f, 100f, 200f, 120f), linkPage = 1))
        assertTrue(document.save())
        document.close()

        val reopened = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        assertEquals(1, reopened.annotations(0).single { it.id == link.id }.linkPage)
        reopened.close()
        actor.close()
    }

    private companion object {
        /** Points: MuPDF stores reals at single precision, so a round trip may move a value by a few thousandths. */
        const val TOLERANCE = 0.01f
    }
}

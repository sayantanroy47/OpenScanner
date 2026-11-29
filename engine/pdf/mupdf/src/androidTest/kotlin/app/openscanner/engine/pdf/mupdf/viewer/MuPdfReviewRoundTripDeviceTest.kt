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
import app.openscanner.engine.pdf.viewer.TileRequest
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * The review workflow through MuPDF (FR-ANN-007 to FR-ANN-013): every kind this phase adds is written, saved incrementally,
 * read back by a fresh open, and checked field by field. The type, rectangle, colour, contents, author, reply link (/IRT),
 * review state (/State), cloud, dashed border, callout, line endings, link target, stamp name and voice file come back as they
 * were written; and flattening bakes the annotations into the pages and leaves the links.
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
        offsets.forEach { table.append(String.format(Locale.ROOT, "%010d 00000 n \n", it)) }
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
        // What the open document holds before the save: the save and the fresh open must not move any of it.
        val stated = document.annotations(0)
        assertEquals("every review annotation is on the page before the save", written.size, stated.size)
        assertEquals(
            "the voice comment's file is on the page before the save",
            "comment.m4a",
            stated.single { it.kind == AnnotationKind.FILE_ATTACHMENT }.attachment?.name,
        )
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
        written.indices.forEach { i ->
            val expected = written[i]
            val actual = back[i]
            val what = expected.kind.name
            assertEquals("kind of $what", expected.kind, actual.kind)
            assertEquals("id of $what is the object number it was written under", expected.id, actual.id)
            assertSameRect(stated[i].rect, actual.rect, "$what as the open document held it")
            StoredAnnotationRect.requested(expected)?.let { assertSameRect(it, actual.rect, "$what as it was asked for") }
            assertSameColour(stated[i].color, actual.color, "$what as the open document held it")
            // The app writes no colour for a stamp (annot_apply): a standard stamp keeps MuPDF's red rubber-stamp ink.
            if (expected.kind != AnnotationKind.STAMP) assertSameColour(expected.color, actual.color, what)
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
        // The second save appends after the first: the note the first save wrote is still in the file (DU1).
        assertTrue("the first save's note is still there", reopened.annotations(0).any { it.id == note.id })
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
        val inSession = document.annotations(0).map { "${it.id}:${it.kind}:${it.status}" }
        assertTrue(document.save())
        document.close()

        val reopened = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val listed = reopened.annotations(0)
        val back = listed.firstOrNull { it.id == note.id }
        // DU1: the second incremental save of the open document cut off the first one's update, so the page lost the note.
        assertTrue(
            "note ${note.id} comes back; the open document held $inSession, the file lists " +
                listed.map { "${it.id}:${it.kind}:${it.status}" },
            back != null,
        )
        assertEquals(ReviewStatus.REJECTED, back!!.status)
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
        // MuPDF draws a standard stamp at the proportions of its drawing, centred in the box asked for, and stores that box.
        assertSameRect(StoredAnnotationRect.requested(stamp)!!, back.rect, "standard stamp")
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

    @Test
    fun a_dashed_border_survives_an_incremental_save_and_a_fresh_open_and_can_be_made_solid_again() = runBlocking {
        val file = File(context.cacheDir, "review-dashed.pdf")
        file.writeBytes(blankPdf())
        val actor = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val document = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val dashed = listOf(
            PdfAnnotation(0, 0, AnnotationKind.RECTANGLE, PdfRect(40f, 40f, 160f, 110f), borderWidth = 2f, dashed = true),
            PdfAnnotation(0, 0, AnnotationKind.ELLIPSE, PdfRect(200f, 40f, 300f, 100f), borderWidth = 2f, dashed = true),
            PdfAnnotation(
                0, 0, AnnotationKind.LINE, PdfRect(100f, 300f, 300f, 340f), borderWidth = 1.5f, dashed = true,
                vertices = listOf(PdfPoint(110f, 310f), PdfPoint(290f, 330f)),
            ),
            PdfAnnotation(
                0, 0, AnnotationKind.INK, PdfRect(50f, 400f, 150f, 450f), borderWidth = 2f, dashed = true,
                strokes = listOf(listOf(PdfPoint(55f, 405f), PdfPoint(100f, 440f), PdfPoint(145f, 410f))),
            ),
        ).map { document.add(it) }
        val solid = document.add(PdfAnnotation(0, 0, AnnotationKind.RECTANGLE, PdfRect(400f, 40f, 500f, 100f), borderWidth = 2f))
        assertTrue(document.save())
        document.close()

        val reopened = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        val back = reopened.annotations(0)
        dashed.forEach { written ->
            assertTrue("${written.kind} is dashed", back.single { it.id == written.id }.dashed)
        }
        assertFalse("the solid rectangle is solid", back.single { it.id == solid.id }.dashed)
        val rectangle = back.single { it.id == dashed.first().id }
        assertTrue(reopened.update(rectangle.copy(dashed = false)))
        assertTrue(reopened.save())
        reopened.close()

        val again = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        assertFalse("the rectangle made solid is solid", again.annotations(0).single { it.id == rectangle.id }.dashed)
        again.close()
        actor.close()
    }

    /** The pixels of a tile that are not white paper: something is drawn there. */
    private fun inkedPixels(rgba: ByteArray): Int {
        var count = 0
        var at = 0
        while (at + 3 < rgba.size) {
            val r = rgba[at].toInt() and 0xFF
            val g = rgba[at + 1].toInt() and 0xFF
            val b = rgba[at + 2].toInt() and 0xFF
            if (r < 200 || g < 200 || b < 200) count++
            at += 4
        }
        return count
    }

    @Test
    fun flattening_bakes_the_annotations_into_the_pages_and_keeps_the_links() = runBlocking {
        val file = File(context.cacheDir, "review-flatten.pdf")
        file.writeBytes(blankPdf())
        val original = file.readBytes()
        val actor = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val document = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        document.add(
            PdfAnnotation(
                0, 0, AnnotationKind.RECTANGLE, PdfRect(40f, 40f, 160f, 110f), PdfColor(0.8f, 0.1f, 0.1f),
                borderWidth = 4f, fill = PdfColor(0.1f, 0.1f, 0.8f),
            ),
        )
        document.add(PdfAnnotation(0, 1, AnnotationKind.NOTE, PdfRect(50f, 60f, 74f, 84f), contents = "Flatten me"))
        val link = document.add(
            PdfAnnotation(0, 0, AnnotationKind.LINK, PdfRect(100f, 360f, 260f, 380f), linkUri = "https://openscanner.app"),
        )

        assertTrue("there was something to flatten", document.flatten())
        assertEquals("only the link is left on page 0", listOf(link.id), document.annotations(0).map { it.id })
        assertTrue("nothing is left on page 1", document.annotations(1).isEmpty())
        val tile = document.renderTile(TileRequest(page = 0, scale = 1f, left = 40, top = 40, width = 120, height = 70))
        assertTrue("the rectangle is still drawn on the page", tile != null && inkedPixels(tile.rgba) > 1000)
        assertFalse("a second flatten has nothing to do", document.flatten())
        assertTrue(document.save())
        document.close()

        val saved = file.readBytes()
        assertTrue("the original bytes are still the start of the file", saved.copyOfRange(0, original.size).contentEquals(original))
        val reopened = MuPdfDocument.open(JniPdfNative, PdfSource.FilePath(file), null, actor)
        assertEquals(listOf(AnnotationKind.LINK), reopened.annotations(0).map { it.kind })
        assertTrue(reopened.annotations(1).isEmpty())
        val again = reopened.renderTile(TileRequest(page = 0, scale = 1f, left = 40, top = 40, width = 120, height = 70))
        assertTrue("the flattened drawing is saved with the page", again != null && inkedPixels(again.rgba) > 1000)
        reopened.close()
        actor.close()
    }

    private companion object {
        /** Points: MuPDF stores reals at single precision, so a round trip may move a value by a few thousandths. */
        const val TOLERANCE = 0.01f
    }
}

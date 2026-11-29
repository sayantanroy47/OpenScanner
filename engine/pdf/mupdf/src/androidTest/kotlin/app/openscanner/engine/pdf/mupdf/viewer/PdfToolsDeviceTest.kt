// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.engine.pdf.mupdf.MuPdfEngine
import app.openscanner.engine.pdf.viewer.PdfAdvancedDocument
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfSource
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The document tools' native calls, on the device (M4 4.4): layers, embedded files (listed, read, added, removed, and saved as an
 * incremental update), fonts, page usage and the inspector's facts. Written, not run: the orchestrator's device pass runs them.
 *
 * The documents are written here, byte by byte, so every assertion is against content the test made: two layers, one embedded
 * file, one font, one image.
 */
@RunWith(AndroidJUnit4::class)
class PdfToolsDeviceTest {
    private val engine = MuPdfEngine(DefaultAppDispatchers())
    private val cache: File get() = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    private fun writeSample(name: String): File = File(cache, name).also { it.writeBytes(sampleDocument()) }

    private suspend fun open(file: File): PdfAdvancedDocument =
        assertNotNull(engine.open(PdfSource.FilePath(file)) as? PdfAdvancedDocument, "the reader is an advanced document")

    /** [PdfAdvancedDocument] has no close of its own; the same document is a [PdfDocument], which does. */
    private suspend fun PdfAdvancedDocument.close() = (this as PdfDocument).close()

    @Test
    fun layers_are_listed_by_name_and_are_all_shown_at_first() = runBlocking {
        val doc = open(writeSample("tools-layers.pdf"))
        try {
            val layers = doc.layers()
            assertEquals(listOf("Notes", "Watermark"), layers.map { it.name })
            assertTrue(layers.all { it.visible })
        } finally {
            doc.close()
        }
    }

    @Test
    fun hiding_a_layer_is_seen_by_the_same_document_afterwards() = runBlocking {
        val doc = open(writeSample("tools-hide.pdf"))
        try {
            doc.setLayerVisible(1, false)
            val layers = doc.layers()
            assertTrue(layers[0].visible)
            assertFalse(layers[1].visible)
        } finally {
            doc.close()
        }
    }

    @Test
    fun an_index_the_document_does_not_have_changes_no_layer() = runBlocking {
        val doc = open(writeSample("tools-bad-layer.pdf"))
        try {
            doc.setLayerVisible(99, false)
            assertTrue(doc.layers().all { it.visible })
        } finally {
            doc.close()
        }
    }

    @Test
    fun embedded_files_are_listed_with_their_type_and_size() = runBlocking {
        val doc = open(writeSample("tools-attachments.pdf"))
        try {
            val files = doc.attachments()
            assertEquals(listOf("a.txt"), files.map { it.name })
            assertEquals("text/plain", files.single().mimeType)
            assertEquals(5L, files.single().size)
        } finally {
            doc.close()
        }
    }

    @Test
    fun an_embedded_file_reads_back_as_the_bytes_that_were_embedded() = runBlocking {
        val doc = open(writeSample("tools-bytes.pdf"))
        try {
            val bytes = assertNotNull(doc.attachmentBytes(0))
            assertEquals("hello", String(bytes, Charsets.UTF_8))
        } finally {
            doc.close()
        }
    }

    @Test
    fun the_inspection_reports_the_version_the_objects_and_what_the_file_holds() = runBlocking {
        val doc = open(writeSample("tools-inspection.pdf"))
        try {
            val inspection = doc.inspection()
            assertEquals("PDF 1.7", inspection.version)
            assertEquals(1, inspection.imageCount)
            assertEquals(1, inspection.embeddedFileCount)
            assertEquals(0, inspection.activeContent.javascript)
            assertFalse(inspection.activeContent.hasAny)
            assertTrue(inspection.fonts.any { it.name == "Helvetica" && !it.embedded })
            assertTrue(inspection.permissions.print)
        } finally {
            doc.close()
        }
    }

    @Test
    fun a_page_reports_the_images_and_the_fonts_it_draws_with() = runBlocking {
        val doc = open(writeSample("tools-page-usage.pdf"))
        try {
            val usage = doc.pageUsage(0)
            assertEquals(0, usage.page)
            assertEquals(1, usage.images)
            assertEquals(listOf("Helvetica"), usage.fonts.map { it.name })
        } finally {
            doc.close()
        }
    }

    @Test
    fun an_added_file_and_a_removed_file_are_saved_and_the_removed_file_is_not_left_in_an_earlier_revision() = runBlocking {
        // R05-011 (round 3) on purpose: after a deletion the save is written again in full, garbage collected, because an
        // incremental update kept the removed file in the file's earlier revision (MuPdfDocument.saveEditsInPlace).
        val original = writeSample("tools-edit-original.pdf")
        val copy = File(cache, "tools-edit-copy.pdf").also { original.copyTo(it, overwrite = true) }
        val editor = open(copy)
        try {
            val index = editor.attachments().single { it.name == "a.txt" }.index
            assertTrue(editor.deleteAttachment(index))
            assertTrue(editor.addAttachment("b.txt", "text/plain", "world".toByteArray(Charsets.UTF_8)))
            assertTrue(editor.saveEditsInPlace())
        } finally {
            editor.close()
        }
        val text = String(copy.readBytes(), Charsets.ISO_8859_1)
        assertEquals(1, Regex("%%EOF").findAll(text).count(), "the file is one revision, not the original with an update appended")
        assertTrue(text.contains("b.txt"), "the added file is named in the file")
        assertFalse(text.contains("a.txt"), "the removed file is gone from the file, not only from its latest revision")
        val reopened = open(copy)
        try {
            assertEquals(listOf("b.txt"), reopened.attachments().map { it.name })
            assertEquals("world", String(assertNotNull(reopened.attachmentBytes(0)), Charsets.UTF_8))
        } finally {
            reopened.close()
        }
    }

    @Test
    fun the_original_file_is_not_written_by_an_edit_to_its_copy() = runBlocking {
        val original = writeSample("tools-untouched.pdf")
        val before = original.readBytes()
        val copy = File(cache, "tools-untouched-copy.pdf").also { original.copyTo(it, overwrite = true) }
        val editor = open(copy)
        try {
            assertTrue(editor.addAttachment("c.txt", "text/plain", "x".toByteArray()))
            assertTrue(editor.saveEditsInPlace())
        } finally {
            editor.close()
        }
        assertTrue(original.readBytes().contentEquals(before))
        // With nothing removed the save is an incremental update: the copy's first bytes are the original's.
        val saved = copy.readBytes()
        assertTrue(saved.size > before.size, "the added file is appended")
        assertTrue(saved.copyOfRange(0, before.size).contentEquals(before), "an add-only save keeps the bytes already in the file")
    }

    /** A one-page PDF with two layers, one embedded file, one font, one image and a line of text. */
    private fun sampleDocument(): ByteArray {
        val pdf = PdfBuilder()
        pdf.plain(
            1,
            "<< /Type /Catalog /Pages 2 0 R " +
                "/OCProperties << /OCGs [5 0 R 6 0 R] /D << /ON [5 0 R 6 0 R] >> >> " +
                "/Names << /EmbeddedFiles << /Names [(a.txt) 7 0 R] >> >> >>",
        )
        pdf.plain(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>")
        pdf.plain(
            3,
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 300] " +
                "/Resources << /Font << /F1 4 0 R >> /XObject << /Im1 8 0 R >> >> /Contents 9 0 R >>",
        )
        pdf.plain(4, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
        pdf.plain(5, "<< /Type /OCG /Name (Notes) >>")
        pdf.plain(6, "<< /Type /OCG /Name (Watermark) >>")
        pdf.plain(7, "<< /Type /Filespec /F (a.txt) /EF << /F 10 0 R >> >>")
        pdf.stream(
            8,
            "/Type /XObject /Subtype /Image /Width 1 /Height 1 /ColorSpace /DeviceGray /BitsPerComponent 8",
            byteArrayOf(0x80.toByte()),
        )
        pdf.stream(9, "", "BT /F1 12 Tf 20 200 Td (Hello) Tj ET".toByteArray(Charsets.ISO_8859_1))
        pdf.stream(10, "/Type /EmbeddedFile /Subtype /text#2Fplain /Params << /Size 5 >>", "hello".toByteArray(Charsets.UTF_8))
        return pdf.finish(size = 11, root = 1)
    }

    /** Writes objects and an xref table, so the file opens without repair. Offsets are counted in bytes. */
    private class PdfBuilder {
        private val out = ByteArrayOutputStream()
        private val offsets = HashMap<Int, Int>()

        init {
            write("%PDF-1.7\n")
        }

        fun plain(num: Int, body: String) {
            offsets[num] = out.size()
            write("$num 0 obj\n$body\nendobj\n")
        }

        fun stream(num: Int, dictionary: String, data: ByteArray) {
            offsets[num] = out.size()
            write("$num 0 obj\n<< $dictionary /Length ${data.size} >>\nstream\n")
            out.write(data)
            write("\nendstream\nendobj\n")
        }

        fun finish(size: Int, root: Int): ByteArray {
            val xref = out.size()
            write("xref\n0 $size\n0000000000 65535 f \n")
            for (num in 1 until size) {
                write(String.format(Locale.ROOT, "%010d 00000 n \n", offsets[num] ?: 0))
            }
            write("trailer\n<< /Size $size /Root $root 0 R >>\nstartxref\n$xref\n%%EOF\n")
            return out.toByteArray()
        }

        private fun write(text: String) {
            out.write(text.toByteArray(Charsets.ISO_8859_1))
        }
    }
}

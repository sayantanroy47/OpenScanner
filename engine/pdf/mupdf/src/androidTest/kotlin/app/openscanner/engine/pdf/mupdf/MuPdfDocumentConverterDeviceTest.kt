// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.pdf.PdfConversionResult
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The XPS conversion on a device (phase 5.4b): an XPS document built in the test, a zip with its parts, is converted to a PDF and
 * the PDF is opened again with MuPDF's own reader. NOT RUN: written with the rest of the phase, for the device pass.
 */
@RunWith(AndroidJUnit4::class)
class MuPdfDocumentConverterDeviceTest {
    private val converter = MuPdfDocumentConverter(TestDispatchers(eager = true))
    private val scratch = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir

    @Test
    fun twoPageXpsBecomesTwoPagesOfTheSameSize() = runTest {
        val source = xpsFile("two-pages.xps", pages = 2, width = 816, height = 1056)
        val destination = File(scratch, "two-pages.pdf")

        val result = converter.convert(source.absolutePath, ".xps", destination.absolutePath, "Two pages")

        val converted = assertIs<PdfConversionResult.Converted>(result)
        assertEquals(2, converted.pageCount)
        assertTrue(destination.length() > 0)
        assertEquals(2, pdfPageCount(destination))
        assertEquals(listOf(612f, 792f), pdfPageSize(destination, 0))
    }

    @Test
    fun aSingleLandscapePageKeepsItsOwnSize() = runTest {
        val source = xpsFile("landscape.xps", pages = 1, width = 1056, height = 816)
        val destination = File(scratch, "landscape.pdf")

        val result = converter.convert(source.absolutePath, ".xps", destination.absolutePath, "Landscape")

        assertIs<PdfConversionResult.Converted>(result)
        assertEquals(listOf(792f, 612f), pdfPageSize(destination, 0))
    }

    @Test
    fun aFileThatIsNotAnXpsDocumentFails() = runTest {
        val source = File(scratch, "not-xps.xps").apply { writeBytes("plain text".toByteArray()) }
        val destination = File(scratch, "not-xps.pdf")

        val result = converter.convert(source.absolutePath, ".xps", destination.absolutePath, "Nope")

        assertIs<PdfConversionResult.Failed>(result)
    }

    /** Opens [file] with the edit session's reader and returns its page count. */
    private fun pdfPageCount(file: File): Int {
        val session = NativePdfEdit.begin()
        try {
            val document = NativePdfEdit.open(session, file.absolutePath, "")
            return NativePdfEdit.pageCount(session, document)
        } finally {
            NativePdfEdit.end(session)
        }
    }

    /** The crop-box width and height of page [index] of [file], in points. */
    private fun pdfPageSize(file: File, index: Int): List<Float> {
        val session = NativePdfEdit.begin()
        try {
            val document = NativePdfEdit.open(session, file.absolutePath, "")
            val box = NativePdfEdit.pageBox(session, document, index)
            return listOf(box[0], box[1])
        } finally {
            NativePdfEdit.end(session)
        }
    }

    /**
     * An XPS zip with [pages] fixed pages of [width] by [height] XPS units, each with one filled path. An XPS unit is 1/96 inch, so a
     * Letter page (612 by 792 points) is 816 by 1056 units.
     */
    private fun xpsFile(name: String, pages: Int, width: Int, height: Int): File {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.entry("[Content_Types].xml", CONTENT_TYPES)
            zip.entry("_rels/.rels", ROOT_RELS)
            zip.entry("FixedDocSeq.fdseq", SEQUENCE)
            zip.entry("Documents/1/FixedDoc.fdoc", fixedDocument(pages))
            for (page in 1..pages) {
                zip.entry("Documents/1/Pages/$page.fpage", fixedPage(width, height))
            }
        }
        return File(scratch, name).apply { writeBytes(out.toByteArray()) }
    }

    private fun ZipOutputStream.entry(name: String, text: String) {
        putNextEntry(ZipEntry(name))
        write(text.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private fun fixedDocument(pages: Int): String = buildString {
        append("""<FixedDocument xmlns="http://schemas.microsoft.com/xps/2005/06">""")
        for (page in 1..pages) append("""<PageContent Source="Pages/$page.fpage"/>""")
        append("</FixedDocument>")
    }

    private fun fixedPage(width: Int, height: Int): String =
        """<FixedPage Width="$width" Height="$height" xmlns="http://schemas.microsoft.com/xps/2005/06">""" +
            """<Path Data="M 100,100 L 300,100 L 300,300 L 100,300 Z" Fill="#FF000000"/>""" +
            "</FixedPage>"

    private companion object {
        const val CONTENT_TYPES = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""" +
            """<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""" +
            """<Default Extension="xml" ContentType="text/xml"/>""" +
            """<Default Extension="fdseq" ContentType="application/vnd.ms-package.xps-fixeddocumentsequence+xml"/>""" +
            """<Default Extension="fdoc" ContentType="application/vnd.ms-package.xps-fixeddocument+xml"/>""" +
            """<Default Extension="fpage" ContentType="application/vnd.ms-package.xps-fixedpage+xml"/>""" +
            "</Types>"

        const val ROOT_RELS = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
            """<Relationship Id="rId1" Type="http://schemas.microsoft.com/xps/2005/06/fixedrepresentation" """ +
            """Target="/FixedDocSeq.fdseq"/>""" +
            "</Relationships>"

        const val SEQUENCE = """<?xml version="1.0" encoding="utf-8"?>""" +
            """<FixedDocumentSequence xmlns="http://schemas.microsoft.com/xps/2005/06">""" +
            """<DocumentReference Source="Documents/1/FixedDoc.fdoc"/>""" +
            "</FixedDocumentSequence>"
    }
}

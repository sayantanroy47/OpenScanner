// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf.viewer

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.engine.pdf.mupdf.MuPdfEngine
import app.openscanner.engine.pdf.viewer.TileRequest
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * NFR-PERF-006 (M3 3.1): a 500-page PDF shows its first page in under 300 ms, measured from opening the file to the first
 * page's tile in hand.
 *
 * **Device lane, written and not run in this phase.** The native library runs only on a device or an emulator, so this test is
 * an androidTest and it is not part of the host lane. The 120 Hz frame criterion of the same NFR is device sign-off and is not
 * measured here.
 */
@RunWith(AndroidJUnit4::class)
class FirstPageBudgetDeviceTest {
    @Test
    fun a_500_page_document_shows_its_first_page_within_300_milliseconds() = runBlocking {
        val file = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "perf-500.pdf")
        file.writeBytes(fixturePdf(pages = 500))
        val engine = MuPdfEngine(DefaultAppDispatchers())

        val started = System.nanoTime()
        val document = engine.open(app.openscanner.engine.pdf.viewer.PdfSource.FilePath(file))
        val size = document.pageSize(0)
        val scale = VIEWER_SCALE
        val tile = document.renderTile(
            TileRequest(
                page = 0,
                scale = scale,
                left = 0,
                top = 0,
                width = (size.width * scale).toInt(),
                height = (size.height * scale).toInt(),
            ),
        )
        val elapsedMillis = (System.nanoTime() - started) / 1_000_000.0
        document.close()

        assertNotNull(tile)
        assertTrue(elapsedMillis < FIRST_PAGE_BUDGET_MS, "First page took $elapsedMillis ms")
    }

    private companion object {
        /** The scale a fit-width first page is drawn at on a phone: about two pixels a point. */
        const val VIEWER_SCALE = 2f
        const val FIRST_PAGE_BUDGET_MS = 300.0

        /**
         * A PDF of [pages] pages, each with one line of text in Helvetica: the smallest file MuPDF has to parse the whole
         * structure of. Object numbers: 1 catalog, 2 page tree, 3 font, then each page and its content stream in turn.
         */
        fun fixturePdf(pages: Int): ByteArray {
            val objects = ArrayList<String>()
            objects += "<< /Type /Catalog /Pages 2 0 R >>"
            objects += "<< /Type /Pages /Kids [${(0 until pages).joinToString(" ") { "${4 + 2 * it} 0 R" }}] /Count $pages >>"
            objects += "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"
            for (page in 0 until pages) {
                val content = 5 + 2 * page
                objects += "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] " +
                    "/Resources << /Font << /F1 3 0 R >> >> /Contents $content 0 R >>"
                val stream = "BT /F1 24 Tf 72 700 Td (Page ${page + 1}) Tj ET"
                objects += "<< /Length ${stream.length} >>\nstream\n$stream\nendstream"
            }
            val out = ByteArrayOutputStream()
            out.write("%PDF-1.4\n".toByteArray(Charsets.US_ASCII))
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
    }
}

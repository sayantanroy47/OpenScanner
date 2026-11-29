// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.openscanner.core.common.DefaultAppDispatchers
import app.openscanner.core.domain.pdf.workbench.PageOrder
import app.openscanner.core.domain.pdf.workbench.WorkbenchJob
import app.openscanner.core.domain.pdf.workbench.WorkbenchPage
import app.openscanner.core.domain.pdf.workbench.WorkbenchPlan
import app.openscanner.core.domain.pdf.workbench.WorkbenchPlanner
import app.openscanner.core.domain.pdf.workbench.WorkbenchSource
import app.openscanner.core.model.DocumentId
import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWriteResult
import app.openscanner.engine.pdf.mupdf.MuPdfEditor
import app.openscanner.engine.pdf.mupdf.MuPdfExporter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Duplex fronts and backs combine into reading order on the device (phase 5.1, FR-PDF-010). **Written, not run**: it needs the native
 * `os_pdf` library and an emulator or a phone.
 *
 * Each page is `300 + n` points wide for its number n, so the page order of the written file can be read back from MuPDF's own parser.
 * The fronts are pages 1, 3 and 5 of a six-page document; the backs are pages 6, 4 and 2, scanned last sheet first, as an automatic
 * feeder delivers them.
 */
@RunWith(AndroidJUnit4::class)
class PageWorkbenchDuplexDeviceTest {
    // The app's own dispatchers, as the other device tests use: the test fixtures (`core:testing`) are for the JVM lane only.
    private val dispatchers = DefaultAppDispatchers()
    private val exporter = MuPdfExporter(dispatchers)
    private val editor: PdfEditor = MuPdfEditor(dispatchers)

    /** A PDF whose pages are the given numbers, each page's width being `300 + number` points. */
    private fun numberedPdf(folder: File, name: String, numbers: List<Int>): File {
        val target = File(folder, name)
        val grey = InstrumentationRegistry.getInstrumentation().context.assets.open("gray64.jpg").use { it.readBytes() }
        val pages = numbers.map { number ->
            PdfPageImage.Jpeg(bytes = grey, widthPx = 64, heightPx = 64, widthPt = 300f + number, heightPt = 792f, components = 1)
        }
        val written = runBlocking { exporter.write(target.absolutePath, title = name, pages = pages) }
        assertTrue("$name: $written", written is PdfWriteResult.Written)
        return target
    }

    @Test
    fun duplex_fronts_and_reversed_backs_are_written_in_reading_order(): Unit = runBlocking {
        val folder = File(ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir, "duplex-${System.nanoTime()}")
        folder.mkdirs()
        val fronts = numberedPdf(folder, "fronts.pdf", listOf(1, 3, 5))
        val backs = numberedPdf(folder, "backs.pdf", listOf(6, 4, 2))

        val frontInfo = opened(editor.inspect(fronts.absolutePath, null))
        val backInfo = opened(editor.inspect(backs.absolutePath, null))
        val frontId = DocumentId("fronts")
        val backId = DocumentId("backs")
        val sources = listOf(
            WorkbenchSource(frontId, fronts.absolutePath, null, frontInfo.info),
            WorkbenchSource(backId, backs.absolutePath, null, backInfo.info),
        )

        // The planner's duplex order: alternate the fronts with the backs read in reverse.
        val frontPages = (0 until 3).map { WorkbenchPage(documentId = frontId, pageIndex = it) }
        val backPages = (0 until 3).map { WorkbenchPage(documentId = backId, pageIndex = it) }
        val order = PageOrder.interleave(frontPages, backPages, reverseSecond = true)
        val plan = WorkbenchPlanner.plan(WorkbenchJob(title = "duplex", date = "", sources = sources, pages = order))
        assertTrue("plan: $plan", plan is WorkbenchPlan.Assembly)
        plan as WorkbenchPlan.Assembly

        val out = File(folder, "combined.pdf")
        val assembled = editor.assemble(PdfAssembly(out.absolutePath, "combined", plan.sources))
        assertTrue("assemble: $assembled", assembled is PdfWriteResult.Written)

        val combined = opened(editor.inspect(out.absolutePath, null))
        // Page n is 300 + n wide, so the widths read back as the pages 1 to 6 in order.
        assertEquals(listOf(301f, 302f, 303f, 304f, 305f, 306f), combined.info.pages.map { it.widthPt })
    }

    private fun opened(result: PdfOpenResult): PdfOpenResult.Opened {
        assertTrue("inspect: $result", result is PdfOpenResult.Opened)
        return result as PdfOpenResult.Opened
    }
}

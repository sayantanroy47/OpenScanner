// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

import app.openscanner.engine.pdf.PdfAssembly
import app.openscanner.engine.pdf.PdfBookmark
import app.openscanner.engine.pdf.PdfContentEdit
import app.openscanner.engine.pdf.PdfContentResult
import app.openscanner.engine.pdf.PdfEditor
import app.openscanner.engine.pdf.PdfImageInfo
import app.openscanner.engine.pdf.PdfInPlaceResult
import app.openscanner.engine.pdf.PdfInfo
import app.openscanner.engine.pdf.PdfOpenResult
import app.openscanner.engine.pdf.PdfPageInfo
import app.openscanner.engine.pdf.PdfPermissions
import app.openscanner.engine.pdf.PdfReadResult
import app.openscanner.engine.pdf.PdfSourcePage
import app.openscanner.engine.pdf.PdfTextLine
import app.openscanner.engine.pdf.PdfWriteResult
import java.io.File

/**
 * A [PdfEditor] for tests of code that merges PDFs by file. A test's PDF is a file whose text is `pages=N`: [inspect] reads the
 * page count from that text, and a file without it is unreadable. [assemble] records the assembly, and writes a file at its
 * destination that is `pages=` the total of its sources, so a later inspect of the output reads back what was written.
 */
class FakeMarkerPdfEditor : PdfEditor {
    /** Every assembly asked for, in order. */
    val assemblies = mutableListOf<PdfAssembly>()

    /** Every source file inspected, in order. */
    val inspected = mutableListOf<String>()

    override suspend fun inspect(path: String, password: String?): PdfOpenResult {
        inspected += path
        val pages = File(path).takeIf { it.isFile }?.readText()?.trim()?.removePrefix(PREFIX)?.toIntOrNull()
            ?: return PdfOpenResult.Unreadable("pdf_unreadable")
        return PdfOpenResult.Opened(
            PdfInfo(
                pageCount = pages,
                pages = List(pages) { PdfPageInfo(widthPt = 612f, heightPt = 792f, rotation = 0) },
                bookmarks = emptyList<PdfBookmark>(),
                encrypted = false,
                permissions = PdfPermissions.ALL,
            ),
        )
    }

    override suspend fun assemble(assembly: PdfAssembly): PdfWriteResult {
        assemblies += assembly
        val total = assembly.sources.sumOf { it.pages.size }
        val destination = File(assembly.destination)
        destination.parentFile?.mkdirs()
        destination.writeText("$PREFIX$total")
        return PdfWriteResult.Written(assembly.destination, destination.length())
    }

    override suspend fun editInPlace(path: String, password: String?, pages: List<PdfSourcePage>): PdfInPlaceResult =
        error("not used by this test")

    override suspend fun images(path: String, password: String?): PdfReadResult<List<PdfImageInfo>> =
        error("not used by this test")

    override suspend fun textLines(path: String, password: String?, pageIndex: Int): PdfReadResult<List<PdfTextLine>> =
        error("not used by this test")

    override suspend fun editContent(path: String, password: String?, edits: List<PdfContentEdit>): PdfContentResult =
        error("not used by this test")

    companion object {
        /** The text a marker PDF holds before its page count. */
        const val PREFIX = "pages="

        /** The text a marker PDF with [pages] pages holds: what a test's exporter writes for a line. */
        fun markerOf(pages: Int): String = "$PREFIX$pages"
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.export.PageRange
import app.openscanner.engine.office.OfficeDocument
import app.openscanner.engine.office.OfficeExport
import app.openscanner.engine.office.OfficeFile
import app.openscanner.engine.office.OfficeFormat
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PageRenderer
import app.openscanner.engine.pdf.structure.toLayoutPage
import app.openscanner.engine.pdf.viewer.PdfEngine
import app.openscanner.engine.pdf.viewer.PdfSource
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream

/**
 * Turns the pages of a PDF into an office document (M5 5.3, FR-CNV-006, 008, 009, 010): DOCX, PPTX, HTML, Markdown, JSON or EPUB.
 *
 * The text comes from the PDF's own text layer, read through the document engine, so a born-digital PDF keeps its words, its bold
 * lines and its positions. A figure is cut from the page's picture, which the document rasterizer draws. A PDF with no text layer has
 * nothing to convert and says so ([ConversionFailure.NO_TEXT]): making it searchable (M3 5.2) comes first.
 *
 * The file is written to [output] as one document and the stream is closed when it is finished, which is what tells a document
 * provider the file is complete.
 */
class PdfToOffice(
    private val rasterizer: DocumentRasterizer,
    private val pdfEngine: PdfEngine,
    private val builder: OfficeDocumentBuilder,
    private val dispatchers: AppDispatchers,
) {
    /** How many pages [file] has, or 0 when it cannot be opened. */
    suspend fun pageCount(file: File): Int = withContext(dispatchers.io) { rasterizer.pageCount(file) }

    /**
     * Writes the selected [pages] of [file] as [format] to [output], named from [baseName], and returns the file it wrote. [created] is
     * the ISO-8601 instant the document is stamped with, given by the caller so the writers never read the clock.
     */
    suspend fun export(
        file: File,
        baseName: String,
        format: OfficeFormat,
        pages: PageRange,
        created: String,
        output: OutputStream,
    ): OfficeFile = withContext(dispatchers.io) {
        val count = rasterizer.pageCount(file)
        if (count <= 0) throw ConversionException(ConversionFailure.NO_PAGES)
        val indices = pages.indices(count)
        if (indices.isEmpty()) throw ConversionException(ConversionFailure.NO_PAGES)

        // The pictures are drawn while the document is built, so the rasterizer holds the file open across the build: one parse
        // for all the figures rather than one a page.
        val document = rasterizer.withPages(file) { pictures ->
            val sources = sourcePages(file, indices, pictures)
            if (sources.none { it.lines.lines.isNotEmpty() }) throw ConversionException(ConversionFailure.NO_TEXT)
            builder.build(
                title = baseName,
                created = created,
                language = OfficeDocument.UNDETERMINED_LANGUAGE,
                tags = emptyList(),
                pages = sources,
            )
        }
        val written = OfficeExport.deliverable(format, document, baseName)
        output.use { it.write(written.bytes) }
        written
    }

    /** The text, size and picture of each selected page, read from the PDF's own layer. The document is closed once it is read. */
    private suspend fun sourcePages(file: File, indices: List<Int>, pictures: PageRenderer): List<OfficeSourcePage> {
        val document = pdfEngine.open(PdfSource.FilePath(file))
        try {
            return indices.map { index ->
                val size = document.pageSize(index)
                OfficeSourcePage(
                    lines = document.pageText(index).toLayoutPage(size),
                    widthPt = size.width,
                    heightPt = size.height,
                    picture = { pictures.render(index, FIGURE_DPI, MAX_LONG_EDGE_PX)?.jpeg },
                )
            }
        } finally {
            document.close()
        }
    }

    private companion object {
        /** The resolution a figure is cut from: sharp enough to read a chart, small enough to hold in memory on a phone. */
        const val FIGURE_DPI = 150

        /** The long edge a page picture is drawn to, which caps a poster-sized page as the rasterizer does. */
        const val MAX_LONG_EDGE_PX = 2480
    }
}

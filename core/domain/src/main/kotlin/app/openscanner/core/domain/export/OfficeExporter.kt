// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.convert.OfficeDocumentBuilder
import app.openscanner.core.domain.convert.OfficeSourcePage
import app.openscanner.core.model.Document
import app.openscanner.engine.office.OfficeDocument
import app.openscanner.engine.office.OfficeExport
import app.openscanner.engine.office.OfficeFormat
import app.openscanner.engine.ocr.layout.LayoutPage
import kotlinx.coroutines.withContext
import java.io.File

/**
 * A library document as a Word, PowerPoint, HTML, Markdown, JSON or EPUB file (M5 5.3, FR-CNV-006, 008, 009, 010).
 *
 * The text comes from what the pipeline recognised on each page ([linesOf]), so a scanned page keeps its reading order, headings,
 * lists and tables. A page with no text is kept as an empty page, so the page numbers still match the source. A document with no text
 * on any page has nothing to write, and says so (`export_no_text`) rather than writing an empty file.
 *
 * The page size is the page's own shape, set at A4 width, so a portrait scan is a portrait page. The figures of a scan are not cut out
 * (a scan has no figure boxes); they are read as text.
 */
class OfficeExporter(
    override val format: ExportFormat,
    private val dispatchers: AppDispatchers,
    private val builder: OfficeDocumentBuilder,
    /** The recognised lines of page [pageIndex] of [document], or null when the page has none. */
    private val linesOf: suspend (document: Document, pageIndex: Int) -> LayoutPage?,
) : Exporter {
    private val office: OfficeFormat = when (format) {
        ExportFormat.DOCX -> OfficeFormat.DOCX
        ExportFormat.PPTX -> OfficeFormat.PPTX
        ExportFormat.HTML -> OfficeFormat.HTML
        ExportFormat.MARKDOWN -> OfficeFormat.MARKDOWN
        ExportFormat.JSON -> OfficeFormat.JSON
        ExportFormat.EPUB -> OfficeFormat.EPUB
        else -> throw IllegalArgumentException("An office document is not written as $format")
    }

    override suspend fun export(
        document: Document,
        pages: List<ExportPage>,
        spec: ExportSpec,
        destination: String,
    ): ExportArtifact = withContext(dispatchers.io) {
        if (pages.isEmpty()) throw ExportException("export_no_pages")

        val sources = pages.map { page ->
            val ratio = if (page.sheetWidthPx > 0) page.sheetHeightPx.toFloat() / page.sheetWidthPx else A4_RATIO
            OfficeSourcePage(
                lines = linesOf(document, page.index) ?: LayoutPage(emptyList()),
                widthPt = A4_WIDTH_PT,
                heightPt = A4_WIDTH_PT * ratio,
                picture = { page.jpeg },
            )
        }
        if (sources.none { it.lines.lines.isNotEmpty() }) throw ExportException("export_no_text")

        val stem = FilenameTemplate.sanitise(
            FilenameTemplate.resolve(spec.filename ?: FilenameTemplate.DEFAULT, document, pages.size),
        )
        val built: OfficeDocument = builder.build(
            title = document.title,
            created = document.createdAt.toString(),
            language = OfficeDocument.UNDETERMINED_LANGUAGE,
            tags = emptyList(),
            pages = sources,
        )
        val bytes = OfficeExport.deliverable(office, built, stem).bytes
        val target = File(destination)
        target.parentFile?.mkdirs()
        writeAtomically(target, bytes)
        ExportArtifact(
            path = target.absolutePath,
            format = format,
            mimeType = format.mimeType,
            sizeBytes = target.length(),
            displayName = FilenameTemplate.withExtension(stem, format),
        )
    }

    /** The same tmp-then-rename discipline the rest of the app uses (ARD 7.5). */
    private fun writeAtomically(target: File, bytes: ByteArray) {
        val temp = File(target.parentFile, "${target.name}.tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(target)) {
            target.delete()
            if (!temp.renameTo(target)) {
                temp.delete()
                throw ExportException("export_write_failed")
            }
        }
    }

    private companion object {
        /** The width a page is set at, in points: A4, the paper most scanned documents are. */
        const val A4_WIDTH_PT = 595f

        /** The shape of an A4 page when the render's size is not known: its height over its width. */
        const val A4_RATIO = 842f / 595f
    }
}

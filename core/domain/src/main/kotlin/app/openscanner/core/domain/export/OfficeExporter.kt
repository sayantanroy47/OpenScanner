// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.convert.OfficeDocumentBuilder
import app.openscanner.core.domain.convert.OfficeSourcePage
import app.openscanner.core.model.Document
import app.openscanner.engine.ocr.layout.LayoutPage
import app.openscanner.engine.office.OfficeDocument
import app.openscanner.engine.office.OfficeExport
import app.openscanner.engine.office.OfficeFormat
import kotlinx.coroutines.withContext
import java.io.File
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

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
            created = localTimestamp(document.createdAt.toEpochMilliseconds(), ZoneId.systemDefault()),
            language = OfficeDocument.UNDETERMINED_LANGUAGE,
            tags = emptyList(),
            pages = sources,
        )
        val bytes = OfficeExport.deliverable(office, built, stem).bytes
        val target = File(destination)
        AtomicFile.writeBytes(target, bytes)
        ExportArtifact(
            path = target.absolutePath,
            format = format,
            mimeType = format.mimeType,
            sizeBytes = target.length(),
            displayName = FilenameTemplate.withExtension(stem, format),
        )
    }

    internal companion object {
        /**
         * The moment [epochMillis] as the person's clock read it, with its offset, to the second (`2026-10-18T01:30:00+05:30`). The
         * writers take the date of a Markdown note from it, so a scan made at half past one in the morning in India is dated that day,
         * not the day before as its UTC instant was; an EPUB turns it back to UTC itself.
         */
        fun localTimestamp(epochMillis: Long, zone: ZoneId): String =
            java.time.Instant.ofEpochMilli(epochMillis).atZone(zone).truncatedTo(ChronoUnit.SECONDS)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX"))

        /** The width a page is set at, in points: A4, the paper most scanned documents are. */
        const val A4_WIDTH_PT = 595f

        /** The shape of an A4 page when the render's size is not known: its height over its width. */
        const val A4_RATIO = 842f / 595f
    }
}

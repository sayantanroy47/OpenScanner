// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.model.Document
import app.openscanner.core.model.PaperPreset
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.PdfWriteResult
import kotlinx.coroutines.withContext

/**
 * The PDF export (FR-CNV-005: a searchable PDF is the default export).
 *
 * It converts the pages the caller selected into the writer's own value type and hands them over one
 * at a time, so the engine never holds the whole document. Page geometry comes from the export spec's
 * paper preset when there is one, and from the page's own pixel aspect ratio otherwise: an A4 preset
 * makes every page A4, an `AUTO` preset keeps each page's own shape.
 *
 * The text layer is passed through when the caller has OCR results (Phase 9). Until then
 * `textLayers` is null, which the writer treats as "no searchable text" rather than as an error.
 */
class PdfDocumentExporter(
    private val pdf: PdfExporter,
    private val dispatchers: AppDispatchers,
) : Exporter {
    override val format: ExportFormat = ExportFormat.PDF

    override suspend fun export(
        document: Document,
        pages: List<ExportPage>,
        spec: ExportSpec,
        destination: String,
    ): ExportArtifact = withContext(dispatchers.io) {
        if (pages.isEmpty()) throw ExportException("export_no_pages")
        val enginePages = pages.map { page -> page.toEnginePage(spec.pageSize) }
        val title = FilenameTemplate.resolve(
            spec.filename ?: FilenameTemplate.DEFAULT,
            document,
            pages.size,
        )

        val textLayers: List<List<PdfWord>>? = null

        when (val result = pdf.write(destination, title, enginePages, textLayers)) {
            is PdfWriteResult.Written -> ExportArtifact(
                path = result.path,
                format = format,
                mimeType = format.mimeType,
                sizeBytes = result.sizeBytes,
                displayName = FilenameTemplate.withExtension(
                    FilenameTemplate.sanitise(title),
                    format,
                ),
            )

            is PdfWriteResult.Failed -> throw ExportException(result.reasonKey, result.cause)
        }
    }

    private fun ExportPage.toEnginePage(preset: PaperPreset): PdfPageImage {
        val (widthPt, heightPt) = pageSizeInPoints(this, preset)
        return PdfPageImage.Jpeg(
            bytes = jpeg,
            widthPx = widthPx,
            heightPx = heightPx,
            widthPt = widthPt,
            heightPt = heightPt,
        )
    }
}

/**
 * The size of a page of the PDF, in points (1/72 inch).
 *
 * The export's own paper wins when it names one. Otherwise the page's own sheet does - the paper the user chose in the
 * review screen, or the one a capture mode composed onto (an ID card on A4) - because the render was made for that
 * sheet, and a PDF page of any other size would not print at the size it was composed at. With neither, the page keeps
 * its shape at a nominal 150 DPI. Internal so a test can pin the paper-size maths without going through an export.
 */
internal fun pageSizeInPoints(page: ExportPage, preset: PaperPreset): Pair<Float, Float> {
    val own = page.recipe.pageSize
    val named = preset.widthMm > 0f && preset.heightMm > 0f
    val widthMm = if (named)
        preset.widthMm
    else if (own.hasSheet)
        own.widthMm
    else
        0f
    val heightMm = if (named)
        preset.heightMm
    else if (own.hasSheet)
        own.heightMm
    else
        0f
    if (widthMm > 0f && heightMm > 0f) {
        val portrait = page.heightPx >= page.widthPx
        val width = if (portrait) widthMm else heightMm
        val height = if (portrait) heightMm else widthMm
        return width / 25.4f * 72f to height / 25.4f * 72f
    }
    return page.widthPx * (72f / 150f) to page.heightPx * (72f / 150f)
}

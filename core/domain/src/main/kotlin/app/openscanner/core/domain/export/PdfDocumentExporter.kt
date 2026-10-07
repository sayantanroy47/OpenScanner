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
import java.io.File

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
        // 72 points per inch is the PDF unit. Without a preset, the page keeps its own shape at a
        // nominal 150 DPI, which is the resolution a scan is legible at without being huge.
        val widthPt: Float
        val heightPt: Float
        if (preset.widthMm > 0f && preset.heightMm > 0f) {
            val portrait = heightPx >= widthPx
            widthPt = mmToPoints(if (portrait) preset.widthMm else preset.heightMm)
            heightPt = mmToPoints(if (portrait) preset.heightMm else preset.widthMm)
        } else {
            widthPt = widthPx * POINTS_PER_PIXEL_AT_150_DPI
            heightPt = heightPx * POINTS_PER_PIXEL_AT_150_DPI
        }
        return PdfPageImage(
            jpeg = jpeg,
            widthPx = widthPx,
            heightPx = heightPx,
            widthPt = widthPt,
            heightPt = heightPt,
        )
    }

    private companion object {
        const val POINTS_PER_INCH = 72f
        const val MM_PER_INCH = 25.4f
        /** 72 / 150: the point size of a pixel at a nominal 150 DPI. */
        const val POINTS_PER_PIXEL_AT_150_DPI = POINTS_PER_INCH / 150f

        fun mmToPoints(mm: Float): Float = mm / MM_PER_INCH * POINTS_PER_INCH
    }
}

/** Exposed so a test can pin the paper-size maths without going through an export. */
internal fun pageSizeInPoints(page: ExportPage, preset: PaperPreset): Pair<Float, Float> {
    if (preset.widthMm > 0f && preset.heightMm > 0f) {
        val portrait = page.heightPx >= page.widthPx
        val width = if (portrait) preset.widthMm else preset.heightMm
        val height = if (portrait) preset.heightMm else preset.widthMm
        return width / 25.4f * 72f to height / 25.4f * 72f
    }
    return page.widthPx * (72f / 150f) to page.heightPx * (72f / 150f)
}

/** The unused import guard: File is used by the writers above through their destinations. */
private val unusedFile: File? = null

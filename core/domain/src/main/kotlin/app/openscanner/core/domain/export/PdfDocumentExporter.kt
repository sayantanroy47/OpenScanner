// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.export

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.model.Document
import app.openscanner.core.model.PaperPreset
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfTextLayer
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
 * The text layer is the page's recorded OCR text (M1 1.11-05), drawn invisibly over the picture. With
 * [ExportSpec.includeTextLayer] off the writer is given no layers at all, which it treats as "no searchable text".
 */
class PdfDocumentExporter(
    private val pdf: PdfExporter,
    private val dispatchers: AppDispatchers,
    /** A page's recorded text, or null when it has none; the source of the invisible text layer (FR-OCR-004). */
    private val textOf: suspend (document: Document, pageIndex: Int) -> OcrPageResult? = { _, _ -> null },
    /**
     * The reader of one export's page texts, asked once per export. The app reads the document's page list here once, rather
     * than once a page as [textOf] would; by default every page goes to [textOf].
     */
    private val textsOf: suspend (document: Document) -> (suspend (pageIndex: Int) -> OcrPageResult?) = { document ->
        { pageIndex -> textOf(document, pageIndex) }
    },
    /** The files an exported PDF carries: an evidence document's signed record (M1 1.23-03); none for any other. */
    private val attachmentsOf: suspend (document: Document) -> List<app.openscanner.engine.pdf.PdfAttachment> = {
        emptyList()
    },
    /** The paper a page that names none is fitted to when its shape is no standard sheet's (A4-D1): the region's own. */
    private val regionPaper: () -> PaperPreset = RegionPaper::default,
) : Exporter {
    override val format: ExportFormat = ExportFormat.PDF

    override suspend fun export(
        document: Document,
        pages: List<ExportPage>,
        spec: ExportSpec,
        destination: String,
    ): ExportArtifact = withContext(dispatchers.io) {
        if (pages.isEmpty()) throw ExportException("export_no_pages")
        // A sequence, so each page's picture is read as the writer reaches it and let go after (M1 1.24).
        val paper = regionPaper()
        val enginePages = pages.asSequence().map { page -> page.toEnginePage(spec.pageSize, paper) }
        val title = FilenameTemplate.resolve(
            spec.filename ?: FilenameTemplate.DEFAULT,
            document,
            pages.size,
        )

        // The layer is one list of words per page: empty for a page with no text, so the file's structure does not depend on
        // whether OCR has run. With the switch off there is no layer and no text font at all.
        val textLayers: List<List<PdfWord>>? = if (spec.includeTextLayer) {
            val text = textsOf(document)
            pages.map { page -> unmasked(text(page.index)?.let { PdfTextLayer.of(it) }.orEmpty(), page.index, spec) }
        } else {
            null
        }

        val textFor: ((Int) -> List<PdfWord>)? = textLayers?.let { layers ->
            { index -> layers.getOrElse(index) { emptyList() } }
        }
        when (val result = pdf.write(destination, title, enginePages, textFor, attachmentsOf(document))) {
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

    /**
     * [words] without any word a mask of page [pageIndex] touches (A4a-001). A share-safe copy blacks out the picture; a word left in
     * the invisible layer under the black box would still be found by search and copied by a select-all, which is the leak a redaction
     * exists to stop. The share sheet already turns the layer off for a masked copy; this holds for every other caller too.
     */
    private fun unmasked(words: List<PdfWord>, pageIndex: Int, spec: ExportSpec): List<PdfWord> {
        if (spec.masks.isEmpty() || words.isEmpty()) return words
        val regions = spec.masks.filter { it.pageIndex == pageIndex }.flatMap { it.regions }
        if (regions.isEmpty()) return words
        return words.filter { word ->
            regions.none { region ->
                word.left < region.right && word.right > region.left && word.top < region.bottom && word.bottom > region.top
            }
        }
    }

    private fun ExportPage.toEnginePage(preset: PaperPreset, paper: PaperPreset): PdfPageImage {
        val (widthPt, heightPt) = pageSizeInPoints(this, preset, paper)
        val bits = bilevel
        if (bits != null) {
            return PdfPageImage.Bilevel(bits, widthPx, heightPx, widthPt, heightPt)
        }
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
 * sheet, and a PDF page of any other size would not print at the size it was composed at. With neither, the page is the
 * standard sheet its shape is (A4, Letter, Legal), or keeps its shape fitted inside [regionPaper] ([RegionPaper], A4-D1): a
 * render's pixel count says nothing about the paper, so no nominal DPI is assumed. Internal so a test can pin the paper-size
 * maths without going through an export.
 */
internal fun pageSizeInPoints(
    page: ExportPage,
    preset: PaperPreset,
    regionPaper: PaperPreset = RegionPaper.default(),
): Pair<Float, Float> {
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
        val portrait = page.sheetHeightPx >= page.sheetWidthPx
        val width = if (portrait) widthMm else heightMm
        val height = if (portrait) heightMm else widthMm
        return width / 25.4f * 72f to height / 25.4f * 72f
    }
    val (sheetWidthMm, sheetHeightMm) = RegionPaper.sizeMm(page.sheetWidthPx, page.sheetHeightPx, regionPaper)
    return sheetWidthMm / 25.4f * 72f to sheetHeightMm / 25.4f * 72f
}

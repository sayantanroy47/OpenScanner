// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.pdf.PageProgress
import app.openscanner.core.domain.pdf.PdfToolActions
import app.openscanner.core.domain.proactive.BlankPages
import app.openscanner.core.domain.stack.SeparatorReader
import app.openscanner.engine.barcode.BarcodeDecoder
import app.openscanner.engine.imaging.Deskew
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.LumaImage
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.TextRecognizer
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PdfExporter
import app.openscanner.engine.pdf.PdfPageImage
import app.openscanner.engine.pdf.PdfPageInfo
import app.openscanner.engine.pdf.PdfTextLayer
import app.openscanner.engine.pdf.PdfWord
import app.openscanner.engine.pdf.PdfWriteResult
import app.openscanner.engine.pdf.RasterizedPage
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/** What a page of a source is, for splitting and for removing blanks (FR-PDF-011). */
enum class PageKind {
    /** A page with something on it that is not a separator. */
    CONTENT,

    /** A page with almost no ink on it, and no recognised text. */
    BLANK,

    /** A separator sheet: a barcode that reads as the separator payload. */
    SEPARATOR,
}

/** How pictures are made from a file's pages: resolution, straightening, and whether each gets a searchable text layer (FR-PDF-016). */
data class RasterOptions(val dpi: Int, val deskew: Boolean, val ocr: Boolean)

/** A failure of [PageRasterWriter], as the key a screen explains. */
class RasterFailure(val reasonKey: String, cause: Throwable? = null) : RuntimeException(reasonKey, cause)

/**
 * Makes pictures of pages and writes them as an image-only PDF, one page at a time (FR-PDF-011, 016).
 *
 * A page is rendered, straightened and (when asked) read for its text, and its picture is written to the scratch area before the next
 * page is started. The PDF is then written from those files as a sequence, so only one picture is held in memory at a time, however long
 * the document is. Every collaborator is an interface, so a host test can drive the whole path with fakes.
 *
 * Classification renders each page at a low resolution: a page with a separator barcode is a separator, a page with almost no ink is blank.
 * A barcode decoder that is not available makes separators undetectable, and the caller is told so rather than given no separators.
 */
class PageRasterWriter(
    private val rasterizer: DocumentRasterizer,
    private val exporter: PdfExporter,
    /** Turns a picture level, which the deskew uses (see [straightenerOf]); the identity when a picture needs no turn. */
    private val straighten: suspend (RasterizedPage) -> RasterizedPage,
    private val pixels: PixelCodec,
    private val barcodes: BarcodeDecoder,
    /** The recogniser for the text layer, or null when none is installed on this device. */
    private val recognizer: () -> TextRecognizer?,
    /** The language tags the recogniser is asked for, most preferred first. */
    private val languages: () -> List<String>,
    private val dispatchers: AppDispatchers,
    /** Where the per-page pictures are kept while the PDF is written; cleared after each write. */
    private val scratch: File,
) {
    /**
     * The kind of each of [pages] of [file], in the same order. With [detectSeparators] set and no barcode decoder on the device, this
     * returns null, so the caller can say separators cannot be found instead of finding none.
     */
    suspend fun classify(file: File, pages: List<Int>, detectSeparators: Boolean): List<PageKind>? = withContext(dispatchers.default) {
        if (detectSeparators && !barcodes.isAvailable()) return@withContext null
        rasterizer.withPages(file) { renderer ->
            pages.map { index ->
                val rendered = renderer.render(index, CLASSIFY_DPI, CLASSIFY_EDGE_PX) ?: return@map PageKind.CONTENT
                val image = pixels.decode(rendered.jpeg) ?: return@map PageKind.CONTENT
                if (detectSeparators && isSeparator(image)) return@map PageKind.SEPARATOR
                if (BlankPages.isBlank(image, wordCount = 0)) PageKind.BLANK else PageKind.CONTENT
            }
        }
    }

    private suspend fun isSeparator(image: PixelImage): Boolean {
        val luma = ByteArray(image.width * image.height)
        for (y in 0 until image.height) {
            for (x in 0 until image.width) luma[y * image.width + x] = image.grey(x, y).toByte()
        }
        val texts = barcodes.decode(luma, image.width, image.height).map { it.text }
        return SeparatorReader.read(texts).separator
    }

    /**
     * Writes the [pages] of [file] to [destination] as pictures, titled [title]. [sourcePages] are the sizes of the file's pages, indexed as
     * [pages] are. Returns the write's result. A page whose picture cannot be made fails the whole write, so a file is never written with a
     * page missing; a page the recogniser cannot read is written as a picture with no text layer, which is what the person asked for.
     */
    suspend fun write(
        file: File,
        pages: List<Int>,
        options: RasterOptions,
        destination: String,
        title: String,
        sourcePages: List<PdfPageInfo>,
        onProgress: PageProgress? = null,
    ): PdfWriteResult =
        withContext(dispatchers.io) {
            val recogniser = if (options.ocr) recognizer() ?: return@withContext PdfWriteResult.Failed(REASON_OCR_UNAVAILABLE) else null
            val folder = File(scratch, "raster-${UUID.randomUUID()}").apply { mkdirs() }
            try {
                val pictures = ArrayList<File>(pages.size)
                val sizes = ArrayList<Pair<Int, Int>>(pages.size)
                val words = ArrayList<List<PdfWord>>(pages.size)
                onProgress?.invoke(0, pages.size)
                rasterizer.withPages(file) { renderer ->
                    for ((position, index) in pages.withIndex()) {
                        val rendered = renderer.render(index, options.dpi, MAX_LONG_EDGE_PX)
                            ?: throw RasterFailure(REASON_RENDER)
                        val picture = if (options.deskew) straighten(rendered) else rendered
                        val target = File(folder, "page-$position.jpg")
                        target.writeBytes(picture.jpeg)
                        pictures += target
                        sizes += Pair(picture.widthPx, picture.heightPx)
                        words += if (recogniser != null) readWords(recogniser, picture.jpeg, position) else emptyList()
                        onProgress?.invoke(position + 1, pages.size)
                    }
                }
                val sequence = pictures.indices.asSequence().map { position ->
                    val (widthPx, heightPx) = sizes[position]
                    val dpi = effectiveDpi(options.dpi, sourcePages[pages[position]])
                    PdfPageImage.Jpeg(
                        bytes = pictures[position].readBytes(),
                        widthPx = widthPx,
                        heightPx = heightPx,
                        widthPt = widthPx * POINTS_PER_INCH / dpi,
                        heightPt = heightPx * POINTS_PER_INCH / dpi,
                    )
                }
                val wordsFor: (Int) -> List<PdfWord> = { index -> words.getOrElse(index) { emptyList() } }
                exporter.write(
                    destination = destination,
                    title = title,
                    pages = sequence,
                    textFor = if (recogniser != null) wordsFor else null,
                )
            } catch (failure: RasterFailure) {
                PdfWriteResult.Failed(failure.reasonKey, failure)
            } catch (failure: IOException) {
                // A page that cannot be written, on a full disk for instance, fails the write rather than the app.
                PdfWriteResult.Failed(PdfToolActions.REASON_WRITE, failure)
            } finally {
                folder.deleteRecursively()
            }
        }

    /** The words read from [jpeg], or none when the page has no text or the recogniser cannot read it. */
    private suspend fun readWords(recogniser: TextRecognizer, jpeg: ByteArray, position: Int): List<PdfWord> {
        val outcome = recogniser.recognize(OcrRequest(jpeg = jpeg, pageId = "raster-$position", languageTags = languages()))
        return when (outcome) {
            is OcrOutcome.Recognised -> PdfTextLayer.of(outcome.result)
            OcrOutcome.NoText, is OcrOutcome.Failed -> emptyList()
        }
    }

    companion object {
        /**
         * The deskew the scanner uses (FR-EDT-003): the picture is turned by the small angle that levels its text lines, or returned as it is
         * when it has none to measure or is already level.
         */
        fun straightenerOf(imageOps: ImageOps): suspend (RasterizedPage) -> RasterizedPage = { rendered ->
            val analysis = imageOps.analyse(rendered.jpeg)
            val luma = LumaImage(width = analysis.width, height = analysis.height, luminance = analysis.luminance)
            val angle = Deskew.estimate(luma)
            if (angle == null) {
                rendered
            } else {
                val turned = imageOps.straighten(rendered.jpeg, angle)
                RasterizedPage(turned.jpeg, turned.widthPx, turned.heightPx)
            }
        }

        const val REASON_RENDER = "pdf_render_failed"
        const val REASON_OCR_UNAVAILABLE = "pdf_ocr_unavailable"

        /** Classification reads each page at this resolution, which is enough for a barcode and for ink. */
        const val CLASSIFY_DPI = 100
        const val CLASSIFY_EDGE_PX = 1000

        /** The longest side of a picture a page is made into. */
        const val MAX_LONG_EDGE_PX = 4000

        private const val POINTS_PER_INCH = 72f

        /**
         * The resolution a page's picture really has. The rasteriser caps the longest edge, so a page asked for at a high resolution comes
         * out at a lower one; the picture is then sized in points at that lower resolution, so the page keeps the size of the source page.
         */
        private fun effectiveDpi(requested: Int, page: PdfPageInfo): Float {
            val longestPt = maxOf(page.widthPt, page.heightPt)
            if (longestPt <= 0f) return requested.toFloat()
            return minOf(requested.toFloat(), MAX_LONG_EDGE_PX * POINTS_PER_INCH / longestPt)
        }
    }
}

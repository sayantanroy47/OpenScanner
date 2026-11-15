// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.domain.export.PageRange
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.PixelImage
import app.openscanner.engine.imaging.tiff.RandomAccessTiffSink
import app.openscanner.engine.imaging.tiff.TiffBilevelPage
import app.openscanner.engine.imaging.tiff.TiffCompression
import app.openscanner.engine.imaging.tiff.TiffPage
import app.openscanner.engine.imaging.tiff.TiffRgbPage
import app.openscanner.engine.imaging.tiff.TiffWriter
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.RgbPage
import app.openscanner.engine.pdf.RgbPageRasterizer
import app.openscanner.engine.pdf.RgbPageRenderer
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * The archival formats a PDF's pages can be saved in (FR-CNV-013). Each keeps the page's pixels: nothing is saved as a JPEG
 * and then saved again.
 */
enum class ArchivalFormat(val extension: String, val mimeType: String) {
    /** Lossless PNG, one file per page. */
    PNG("png", "image/png"),

    /** A multi-page TIFF of colour pages, LZW-compressed. */
    TIFF_LZW("tif", "image/tiff"),

    /** A multi-page TIFF of black-and-white pages, CCITT Group 4. The pages are binarised with the imaging engine's threshold. */
    TIFF_G4("tif", "image/tiff"),
}

/**
 * What an archival export is asked to make.
 *
 * @property dpi the resolution each page is drawn at; the renderer does not draw past the long-side cap.
 * @property pages which pages to save, using the export's own page-range syntax.
 */
data class ArchivalOptions(
    val format: ArchivalFormat = ArchivalFormat.PNG,
    val dpi: Int = DEFAULT_DPI,
    val pages: PageRange = PageRange.All,
) {
    companion object {
        const val DEFAULT_DPI = 300

        /** The resolutions the screen offers. */
        val DPI_CHOICES: List<Int> = listOf(200, DEFAULT_DPI)
    }
}

/**
 * Saves the pages of a PDF in archival formats (FR-CNV-013): one lossless PNG per page, or one multi-page TIFF.
 *
 * Colour pages are drawn as raw pixels by the document engine, so no lossy step comes before the file. A black-and-white TIFF is
 * the one exception that changes the pixels: the page is thresholded to one bit, which is what a bilevel page is. Pages are drawn
 * one at a time, so only one page's pixels are in memory at once, and a TIFF is written into the workspace and copied out when it
 * is complete, because the directories are patched as pages are added.
 */
class ArchivalImages(
    private val pictures: RgbPageRasterizer,
    private val scans: DocumentRasterizer,
    private val binariser: ImageOps,
    private val workspace: ConversionWorkspace,
    private val dispatchers: AppDispatchers,
) {
    /** How many pages [file] has, or 0 when it cannot be opened. */
    suspend fun pageCount(file: File): Int = withContext(dispatchers.io) { pictures.pageCount(file) }

    /** Why a file with no pages could not be read: a password it needs, damage, or no pages. Asked once [pageCount] is 0 (A5-019). */
    suspend fun failureOf(file: File): ConversionFailure = withContext(dispatchers.io) { scans.unopenableFailure(file) }

    /**
     * Writes one lossless PNG per selected page into [sink] and returns how many were written. Each file is named from [baseName]
     * and the page number. [onProgress] is told `(pages done, pages to do)`.
     */
    suspend fun exportPngFiles(
        file: File,
        baseName: String,
        options: ArchivalOptions,
        sink: PictureSink,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int = withContext(dispatchers.default) {
        require(options.format == ArchivalFormat.PNG) { "one file per page is for PNG" }
        val indices = selectedPages(file, options)
        // The file is opened once for the whole loop rather than once a page.
        pictures.withRgbPages(file) { pages ->
            indices.forEachIndexed { position, index ->
                val page = colourPage(pages, index, options.dpi)
                // An archival master records its resolution (FADGI and the Library of Congress ask for it), so it prints at size.
                // At the resolution it was drawn at, which is less than asked for when the page is too large for the long-side cap.
                val bytes = withResolution(page.pngBytes(), drawnDpi(pages, index, options.dpi, COLOUR_LONG_EDGE_PX, page))
                val out = sink.create(nameOf(baseName, index), ArchivalFormat.PNG.mimeType)
                    ?: throw ConversionException(ConversionFailure.WRITE_FAILED)
                out.use { it.write(bytes) }
                onProgress(position + 1, indices.size)
            }
        }
        indices.size
    }

    /**
     * Writes every selected page into one multi-page TIFF on [output] and returns how many pages it holds. The stream is closed when
     * the file is complete, which is what tells the document provider the file is finished.
     */
    suspend fun exportTiff(
        file: File,
        options: ArchivalOptions,
        output: OutputStream,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int = withContext(dispatchers.default) {
        // The output is closed on every path, including a refusal before any page is drawn, so the destination is never left open.
        output.use { sink ->
            require(options.format != ArchivalFormat.PNG) { "PNG is written one file per page" }
            val indices = selectedPages(file, options)
            val compression = if (options.format == ArchivalFormat.TIFF_G4) TiffCompression.CCITT_G4 else TiffCompression.LZW
            val temporary = workspace.newFile(options.format.extension)
            try {
                RandomAccessFile(temporary, "rw").use { raf ->
                    val writer = TiffWriter(RandomAccessTiffSink(raf))
                    withTiffPages(file, options) { draw ->
                        indices.forEachIndexed { position, index ->
                            writer.addPage(draw(index), compression)
                            onProgress(position + 1, indices.size)
                        }
                    }
                }
                temporary.inputStream().use { input -> input.copyTo(sink) }
            } finally {
                temporary.delete()
            }
            indices.size
        }
    }

    /** The 0-based indices of the pages the options select; throws when there is nothing to save. */
    private suspend fun selectedPages(file: File, options: ArchivalOptions): List<Int> {
        // A count of 0 is a file that could not be opened (a password, or damage), not a document with nothing in it.
        val count = pictures.pageCount(file)
        if (count <= 0) throw ConversionException(scans.unopenableFailure(file))
        val indices = options.pages.indices(count)
        if (indices.isEmpty()) throw ConversionException(ConversionFailure.NO_PAGES)
        return indices
    }

    /**
     * One page as raw pixels at [dpi], capped on its long side. Without the cap a large page at a high DPI asks for a raw RGB
     * bitmap of unbounded size, which is the allocation the TIFF path must not make.
     */
    private suspend fun colourPage(pages: RgbPageRenderer, index: Int, dpi: Int): RgbPage =
        pages.renderRgb(index, dpi, COLOUR_LONG_EDGE_PX) ?: throw ConversionException(ConversionFailure.RENDER_FAILED)

    /**
     * Runs [block] with a drawer of TIFF pages over [file], held open by the engine the format needs for the whole loop, so a
     * long document is parsed once rather than once a page.
     */
    private suspend fun <T> withTiffPages(
        file: File,
        options: ArchivalOptions,
        block: suspend (draw: suspend (index: Int) -> TiffPage) -> T,
    ): T = if (options.format == ArchivalFormat.TIFF_LZW) {
        pictures.withRgbPages(file) { pages ->
            block { index ->
                val page = colourPage(pages, index, options.dpi)
                TiffRgbPage(page.width, page.height, drawnDpi(pages, index, options.dpi, COLOUR_LONG_EDGE_PX, page), page.rgb)
            }
        }
    } else {
        pictures.withRgbPages(file) { pages -> block { index -> bilevelPage(pages, index, options) } }
    }

    /**
     * One page thresholded to one bit. It is thresholded from the page's RGB as the document engine drew it (A5-012), not from a
     * JPEG of it: the JPEG's ringing around the print is what the threshold would otherwise keep as specks.
     */
    private suspend fun bilevelPage(pages: RgbPageRenderer, index: Int, options: ArchivalOptions): TiffPage {
        val page = colourPage(pages, index, options.dpi)
        val bits = binariser.bilevel(
            PixelImage(page.width, page.height, page.rgb),
            maxOf(page.width, page.height),
        )
        if (bits.widthPx <= 0 || bits.heightPx <= 0) throw ConversionException(ConversionFailure.RENDER_FAILED)
        return TiffBilevelPage(bits.widthPx, bits.heightPx, drawnDpi(pages, index, options.dpi, COLOUR_LONG_EDGE_PX, page), bits.bits)
    }

    private fun nameOf(baseName: String, index: Int): String {
        val stem = FilenameTemplate.sanitise(baseName).ifBlank { "Document" }
        return "${stem}_${(index + 1).toString().padStart(PAGE_NUMBER_DIGITS, '0')}.${ArchivalFormat.PNG.extension}"
    }

    companion object {
        /**
         * The long side of a page drawn as raw pixels, for both the colour and the black-and-white TIFF: the scan ceiling, so a
         * large page cannot allocate unbounded. A page at 300 DPI on US Letter is 3300 pixels on its long side.
         */
        const val COLOUR_LONG_EDGE_PX = 6000

        private const val PAGE_NUMBER_DIGITS = 4
    }
}

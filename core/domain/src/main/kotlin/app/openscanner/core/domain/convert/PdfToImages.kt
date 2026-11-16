// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import android.graphics.Bitmap
import android.os.Build
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.domain.export.PageRange
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.RgbPageRasterizer
import app.openscanner.engine.pdf.RgbPageRenderer
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The picture formats a PDF's pages can be saved as (FR-CNV-002). */
enum class PictureFormat(val extension: String, val mimeType: String) {
    JPG("jpg", "image/jpeg"),
    PNG("png", "image/png"),
    WEBP("webp", "image/webp"),
}

/**
 * What a PDF-to-pictures conversion is asked to make (FR-CNV-002).
 *
 * @property dpi the resolution each page is drawn at; the renderer caps the long side regardless.
 * @property quality 1-100, used by JPG and WebP. PNG is lossless and ignores it.
 * @property pages which pages to save, using the export's own page-range syntax.
 * @property asZip true to put every picture in one ZIP, false for one file per page.
 */
data class PdfToImagesOptions(
    val format: PictureFormat = PictureFormat.JPG,
    val dpi: Int = DEFAULT_DPI,
    val quality: Int = DEFAULT_QUALITY,
    val pages: PageRange = PageRange.All,
    val asZip: Boolean = false,
) {
    companion object {
        const val DEFAULT_DPI = 150
        const val DEFAULT_QUALITY = 90

        /** The resolutions the screen offers. */
        val DPI_CHOICES: List<Int> = listOf(150, 200, 300)
    }
}

/**
 * Where a picture file goes when the pages are not zipped: a new file called [name] for each page, or null when the
 * destination refuses it.
 */
fun interface PictureSink {
    fun create(name: String, mimeType: String): OutputStream?
}

/**
 * The result of a PDF-to-ZIP export: how many pages went into the archive, of how many were selected. [complete] is false when the
 * person stopped the export, in which case the archive is valid and holds the pages written before the stop (A5-018).
 */
data class PictureZip(val written: Int, val total: Int) {
    val complete: Boolean get() = written == total
}

/**
 * Saves the pages of a PDF as pictures (FR-CNV-002), using the MuPDF renderer for the pages.
 *
 * Each page is drawn as raw pixels and encoded once, in the chosen format at the chosen quality (A5-011): a JPG or WebP is not drawn as a
 * JPEG and encoded again. Pages are written one at a time, so only one page's pixels are in memory at once.
 */
class PdfToImages(
    private val rasterizer: DocumentRasterizer,
    private val pictures: RgbPageRasterizer,
    private val dispatchers: AppDispatchers,
) {
    /** How many pages [file] has, or 0 when it cannot be opened. */
    suspend fun pageCount(file: File): Int = withContext(dispatchers.io) { rasterizer.pageCount(file) }

    /** Why a file with no pages could not be read: a password it needs, damage, or no pages. Asked once [pageCount] is 0 (A5-019). */
    suspend fun failureOf(file: File): ConversionFailure = withContext(dispatchers.io) { rasterizer.unopenableFailure(file) }

    /**
     * Writes one picture per selected page into [sink] and returns how many were written. Each file is named from
     * [baseName] and the page number. [onProgress] is told `(pages done, pages to do)`.
     */
    suspend fun exportFiles(
        file: File,
        baseName: String,
        options: PdfToImagesOptions,
        sink: PictureSink,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int = withContext(dispatchers.default) {
        val indices = selectedPages(file, options)
        val digits = digitsFor(indices)
        withEncoder(file, options) { encode ->
            indices.forEachIndexed { position, index ->
                val bytes = encode(index)
                val out = sink.create(nameOf(baseName, index, options, digits), options.format.mimeType)
                    ?: throw ConversionException(ConversionFailure.WRITE_FAILED)
                out.use { it.write(bytes) }
                onProgress(position + 1, indices.size)
            }
        }
        indices.size
    }

    /**
     * Writes the selected pages into one ZIP on [output], and returns how many were written. The stream is closed when the ZIP is finished,
     * which is what tells the document provider the file is complete.
     *
     * [stop] is asked before each page: when it says so, the export ends there. The ZIP is still finished, so it is a valid archive of the
     * pages written, and the result says it is not complete (A5-018).
     */
    suspend fun exportZip(
        file: File,
        baseName: String,
        options: PdfToImagesOptions,
        output: OutputStream,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
        stop: () -> Boolean = { false },
    ): PictureZip = withContext(dispatchers.default) {
        // The output is closed on every path, including the one where there is no page to save: the document provider is
        // waiting on the file to be closed, so a stream left open on a refusal would leave the picked destination unfinished.
        output.use { sink ->
            val indices = selectedPages(file, options)
            val digits = digitsFor(indices)
            var written = 0
            ZipOutputStream(sink).use { zip ->
                withEncoder(file, options) { encode ->
                    for (index in indices) {
                        if (stop()) break
                        val bytes = encode(index)
                        zip.putNextEntry(ZipEntry(nameOf(baseName, index, options, digits)))
                        zip.write(bytes)
                        zip.closeEntry()
                        written++
                        onProgress(written, indices.size)
                    }
                }
            }
            PictureZip(written, indices.size)
        }
    }

    /** The 0-based indices of the pages the options select; throws when there is nothing to save. */
    private suspend fun selectedPages(file: File, options: PdfToImagesOptions): List<Int> {
        // A count of 0 is a file that could not be opened (a password, or damage), not a document with nothing in it.
        val count = rasterizer.pageCount(file)
        if (count <= 0) throw ConversionException(rasterizer.unopenableFailure(file))
        val indices = options.pages.indices(count)
        if (indices.isEmpty()) throw ConversionException(ConversionFailure.NO_PAGES)
        return indices
    }

    /**
     * Runs [block] with an encoder of single pages over [file]. The engine keeps the file open for the whole loop, so an export of
     * many pages parses the PDF once rather than once a page.
     */
    private suspend fun <T> withEncoder(
        file: File,
        options: PdfToImagesOptions,
        block: suspend (encode: suspend (index: Int) -> ByteArray) -> T,
    ): T = pictures.withRgbPages(file) { pages -> block { index -> encodedPage(pages, index, options) } }

    /**
     * One page, drawn as pixels at the chosen resolution and encoded once in the chosen format. A PNG is lossless, so it is the page as
     * drawn; a JPG or WebP is encoded at the chosen quality from those same pixels (A5-011).
     */
    private suspend fun encodedPage(pages: RgbPageRenderer, index: Int, options: PdfToImagesOptions): ByteArray {
        val page = pages.renderRgb(index, options.dpi, MAX_LONG_EDGE_PX)
            ?: throw ConversionException(ConversionFailure.RENDER_FAILED)
        val encoded = if (options.format == PictureFormat.PNG) {
            page.pngBytes()
        } else {
            page.encodedBytes(options.format.compressFormat(), options.quality.coerceIn(1, 100))
        }
        // The picture says the resolution it was drawn at, so it prints at the page's own size.
        return withResolution(encoded, drawnDpi(pages, index, options.dpi, MAX_LONG_EDGE_PX, page))
    }

    /**
     * The digits page numbers are padded to: at least three, and as many as the highest selected page needs. A fixed three would sort
     * page 1000 before page 101 in a folder of a long document.
     */
    private fun digitsFor(indices: List<Int>): Int = maxOf(PAGE_NUMBER_DIGITS, (indices.max() + 1).toString().length)

    private fun nameOf(baseName: String, index: Int, options: PdfToImagesOptions, digits: Int): String {
        val stem = FilenameTemplate.sanitise(baseName).ifBlank { "Document" }
        return "${stem}_${(index + 1).toString().padStart(digits, '0')}.${options.format.extension}"
    }

    private fun PictureFormat.compressFormat(): Bitmap.CompressFormat = when (this) {
        PictureFormat.JPG -> Bitmap.CompressFormat.JPEG

        PictureFormat.PNG -> Bitmap.CompressFormat.PNG

        PictureFormat.WEBP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP
        }
    }

    companion object {
        /** The longest side a page is rendered to. About 6000 px is a 500 mm side at 300 DPI, past any scan. */
        const val MAX_LONG_EDGE_PX = 6000

        /** Page numbers are padded so a folder sorts in page order. */
        private const val PAGE_NUMBER_DIGITS = 3
    }
}

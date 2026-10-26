// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import android.graphics.Bitmap
import android.os.Build
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.UprightBitmap
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.domain.export.PageRange
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PageRenderer
import app.openscanner.engine.pdf.RgbPageRasterizer
import app.openscanner.engine.pdf.RgbPageRenderer
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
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
 * Saves the pages of a PDF as pictures (FR-CNV-002), using the MuPDF renderer for the pages.
 *
 * The renderer hands back JPEG. For a JPG output that JPEG is re-encoded at the chosen quality, and for PNG and WebP the
 * page is decoded and encoded in the target format; a JPG page therefore goes through one extra encoding, which is the
 * price of honouring the quality setting. Pages are written one at a time, so only one decoded page is in memory.
 */
class PdfToImages(
    private val rasterizer: DocumentRasterizer,
    private val pictures: RgbPageRasterizer,
    private val dispatchers: AppDispatchers,
) {
    /** How many pages [file] has, or 0 when it cannot be opened. */
    suspend fun pageCount(file: File): Int = withContext(dispatchers.io) { rasterizer.pageCount(file) }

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
        withEncoder(file, options) { encode ->
            indices.forEachIndexed { position, index ->
                val bytes = encode(index)
                val out = sink.create(nameOf(baseName, index, options), options.format.mimeType)
                    ?: throw ConversionException(ConversionFailure.WRITE_FAILED)
                out.use { it.write(bytes) }
                onProgress(position + 1, indices.size)
            }
        }
        indices.size
    }

    /**
     * Writes every selected page into one ZIP on [output], and returns how many were written. The stream is closed when
     * the ZIP is finished, which is what tells the document provider the file is complete.
     */
    suspend fun exportZip(
        file: File,
        baseName: String,
        options: PdfToImagesOptions,
        output: OutputStream,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int = withContext(dispatchers.default) {
        // The output is closed on every path, including the one where there is no page to save: the document provider is
        // waiting on the file to be closed, so a stream left open on a refusal would leave the picked destination unfinished.
        output.use { sink ->
            val indices = selectedPages(file, options)
            ZipOutputStream(sink).use { zip ->
                withEncoder(file, options) { encode ->
                    indices.forEachIndexed { position, index ->
                        val bytes = encode(index)
                        zip.putNextEntry(ZipEntry(nameOf(baseName, index, options)))
                        zip.write(bytes)
                        zip.closeEntry()
                        onProgress(position + 1, indices.size)
                    }
                }
            }
            indices.size
        }
    }

    /** The 0-based indices of the pages the options select; throws when there is nothing to save. */
    private suspend fun selectedPages(file: File, options: PdfToImagesOptions): List<Int> {
        val count = rasterizer.pageCount(file)
        if (count <= 0) throw ConversionException(ConversionFailure.NO_PAGES)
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
    ): T = if (options.format == PictureFormat.PNG) {
        pictures.withRgbPages(file) { pages -> block { index -> losslessPng(pages, index, options) } }
    } else {
        rasterizer.withPages(file) { pages -> block { index -> encodedPage(pages, index, options) } }
    }

    /** One page, rendered at the chosen resolution and encoded in the chosen format. */
    private suspend fun encodedPage(pages: PageRenderer, index: Int, options: PdfToImagesOptions): ByteArray {
        val rendered = pages.render(index, options.dpi, MAX_LONG_EDGE_PX)
            ?: throw ConversionException(ConversionFailure.RENDER_FAILED)
        val bitmap = UprightBitmap.decode(rendered.jpeg)
            ?: throw ConversionException(ConversionFailure.RENDER_FAILED)
        try {
            return ByteArrayOutputStream().use { out ->
                val quality = options.quality.coerceIn(1, 100)
                if (!bitmap.compress(options.format.compressFormat(), quality, out)) {
                    throw ConversionException(ConversionFailure.RENDER_FAILED)
                }
                out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * One page as a PNG made from the page's own pixels (FR-CNV-013). A JPEG rendering passed through PNG would carry the JPEG's
     * losses into a file that claims to be lossless, so PNG never takes that path.
     */
    private suspend fun losslessPng(pages: RgbPageRenderer, index: Int, options: PdfToImagesOptions): ByteArray {
        val page = pages.renderRgb(index, options.dpi, MAX_LONG_EDGE_PX)
            ?: throw ConversionException(ConversionFailure.RENDER_FAILED)
        return page.pngBytes()
    }

    private fun nameOf(baseName: String, index: Int, options: PdfToImagesOptions): String {
        val stem = FilenameTemplate.sanitise(baseName).ifBlank { "Document" }
        return "${stem}_${(index + 1).toString().padStart(PAGE_NUMBER_DIGITS, '0')}.${options.format.extension}"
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

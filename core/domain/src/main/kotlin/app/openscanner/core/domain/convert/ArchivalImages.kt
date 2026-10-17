// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.convert

import android.graphics.Bitmap
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.domain.export.PageRange
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.tiff.RandomAccessTiffSink
import app.openscanner.engine.imaging.tiff.TiffBilevelPage
import app.openscanner.engine.imaging.tiff.TiffCompression
import app.openscanner.engine.imaging.tiff.TiffPage
import app.openscanner.engine.imaging.tiff.TiffRgbPage
import app.openscanner.engine.imaging.tiff.TiffWriter
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.RgbPage
import app.openscanner.engine.pdf.RgbPageRasterizer
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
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
        indices.forEachIndexed { position, index ->
            val page = colourPage(file, index, options.dpi)
            val bytes = pngBytes(page)
            val out = sink.create(nameOf(baseName, index), ArchivalFormat.PNG.mimeType)
                ?: throw ConversionException(ConversionFailure.WRITE_FAILED)
            out.use { it.write(bytes) }
            onProgress(position + 1, indices.size)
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
        require(options.format != ArchivalFormat.PNG) { "PNG is written one file per page" }
        val indices = selectedPages(file, options)
        val compression = if (options.format == ArchivalFormat.TIFF_G4) TiffCompression.CCITT_G4 else TiffCompression.LZW
        val temporary = workspace.newFile(options.format.extension)
        try {
            RandomAccessFile(temporary, "rw").use { raf ->
                val writer = TiffWriter(RandomAccessTiffSink(raf))
                indices.forEachIndexed { position, index ->
                    writer.addPage(tiffPage(file, index, options), compression)
                    onProgress(position + 1, indices.size)
                }
            }
            temporary.inputStream().use { input -> input.copyTo(output) }
            output.close()
        } finally {
            temporary.delete()
        }
        indices.size
    }

    /** The 0-based indices of the pages the options select; throws when there is nothing to save. */
    private suspend fun selectedPages(file: File, options: ArchivalOptions): List<Int> {
        val count = pictures.pageCount(file)
        if (count <= 0) throw ConversionException(ConversionFailure.NO_PAGES)
        val indices = options.pages.indices(count)
        if (indices.isEmpty()) throw ConversionException(ConversionFailure.NO_PAGES)
        return indices
    }

    /** One page as raw pixels at [dpi], with no cap on its size. */
    private suspend fun colourPage(file: File, index: Int, dpi: Int): RgbPage =
        pictures.renderRgb(file, index, dpi, UNCAPPED) ?: throw ConversionException(ConversionFailure.RENDER_FAILED)

    private suspend fun tiffPage(file: File, index: Int, options: ArchivalOptions): TiffPage {
        if (options.format == ArchivalFormat.TIFF_LZW) {
            val page = colourPage(file, index, options.dpi)
            return TiffRgbPage(page.width, page.height, options.dpi, page.rgb)
        }
        val rendered = scans.render(file, index, options.dpi, SCAN_LONG_EDGE_PX)
            ?: throw ConversionException(ConversionFailure.RENDER_FAILED)
        val bits = binariser.bilevel(rendered.jpeg, maxOf(rendered.widthPx, rendered.heightPx))
        if (bits.widthPx <= 0 || bits.heightPx <= 0) throw ConversionException(ConversionFailure.RENDER_FAILED)
        return TiffBilevelPage(bits.widthPx, bits.heightPx, options.dpi, bits.bits)
    }

    /** The page as a PNG. The pixels are the page's own, so the file is lossless. */
    private fun pngBytes(page: RgbPage): ByteArray {
        val colours = IntArray(page.width * page.height)
        for (index in colours.indices) {
            val at = index * RgbPage.CHANNELS
            val red = page.rgb[at].toInt() and BYTE
            val green = page.rgb[at + 1].toInt() and BYTE
            val blue = page.rgb[at + 2].toInt() and BYTE
            colours[index] = (OPAQUE shl SHIFT_ALPHA) or (red shl SHIFT_RED) or (green shl SHIFT_GREEN) or blue
        }
        val bitmap = Bitmap.createBitmap(colours, page.width, page.height, Bitmap.Config.ARGB_8888)
        try {
            return ByteArrayOutputStream().use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)) {
                    throw ConversionException(ConversionFailure.RENDER_FAILED)
                }
                out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun nameOf(baseName: String, index: Int): String {
        val stem = FilenameTemplate.sanitise(baseName).ifBlank { "Document" }
        return "${stem}_${(index + 1).toString().padStart(PAGE_NUMBER_DIGITS, '0')}.${ArchivalFormat.PNG.extension}"
    }

    companion object {
        /** The long side of a scan page that is binarised. A page at 300 DPI on US Letter is 3300 pixels on its long side. */
        const val SCAN_LONG_EDGE_PX = 6000

        /** No cap on the long side: the page is drawn at the resolution asked for. */
        const val UNCAPPED = 0

        private const val PAGE_NUMBER_DIGITS = 4
        private const val BYTE = 0xFF
        private const val OPAQUE = 0xFF
        private const val SHIFT_ALPHA = 24
        private const val SHIFT_RED = 16
        private const val SHIFT_GREEN = 8

        /** PNG is lossless; the quality argument is ignored by the format. */
        private const val PNG_QUALITY = 100
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.RasterizedPage
import app.openscanner.engine.pdf.RgbPage
import app.openscanner.engine.pdf.RgbPageRasterizer
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Draws the pages of a PDF, or of a multi-page TIFF, with MuPDF (M1 1.12-03, 1.12-04).
 *
 * One reader is opened per call and closed before it returns: a page is drawn when the importer asks for it and not before,
 * and nothing here holds a document open between pages, so an import of a hundred-page PDF holds one page's bitmap at a time.
 */
class MuPdfRasterizer(
    private val dispatchers: AppDispatchers,
) : DocumentRasterizer, RgbPageRasterizer {
    override suspend fun pageCount(file: File): Int = withContext(dispatchers.io) {
        withReader(file) { handle -> NativePdfReader.pageCount(handle).coerceAtLeast(0) } ?: 0
    }

    override suspend fun renderRgb(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RgbPage? =
        withContext(dispatchers.io) {
            withReader(file) { handle ->
                val drawn = NativePdfReader.renderRgb(handle, index, dpi, maxLongEdgePx)
                if (drawn.size == 3) {
                    RgbPage(width = drawn[1] as Int, height = drawn[2] as Int, rgb = drawn[0] as ByteArray)
                } else {
                    null
                }
            }
        }

    override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? =
        withContext(dispatchers.io) {
            withReader(file) { handle ->
                val drawn = NativePdfReader.renderJpeg(handle, index, dpi, maxLongEdgePx, JPEG_QUALITY)
                if (drawn.size == 3) {
                    RasterizedPage(drawn[0] as ByteArray, drawn[1] as Int, drawn[2] as Int)
                } else {
                    null
                }
            }
        }

    private inline fun <T> withReader(file: File, block: (Long) -> T): T? {
        val handle = runCatching { NativePdfReader.open(file.absolutePath) }.getOrDefault(0L)
        if (handle == 0L) return null
        return try {
            if (NativePdfReader.isOpen(handle)) block(handle) else null
        } finally {
            NativePdfReader.close(handle)
        }
    }

    private companion object {
        /** An imported page is an original: it is encoded once, here, and the pipeline reads it from then on. */
        const val JPEG_QUALITY = 92
    }
}

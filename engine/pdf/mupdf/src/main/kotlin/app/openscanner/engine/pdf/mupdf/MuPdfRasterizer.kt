// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.mupdf

import app.openscanner.core.common.AppDispatchers
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PageRenderer
import app.openscanner.engine.pdf.RasterizedPage
import app.openscanner.engine.pdf.RgbPage
import app.openscanner.engine.pdf.RgbPageRasterizer
import app.openscanner.engine.pdf.RgbPageRenderer
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Draws the pages of a PDF, or of a multi-page TIFF, with MuPDF (M1 1.12-03, 1.12-04).
 *
 * One reader is opened per call and closed before it returns: a page is drawn when the importer asks for it and not before,
 * so an import of a hundred-page PDF holds one page's bitmap at a time. A loop over many pages uses [withPages], which keeps
 * one reader open for the loop instead of reparsing the file for every page.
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

    /**
     * Keeps one reader open for the whole of [block], so a loop over pages parses the file once. The reader is not thread-safe,
     * so pages are drawn one at a time. A file that cannot be opened renders every page as null, as [render] does.
     */
    override suspend fun <T> withPages(file: File, block: suspend (PageRenderer) -> T): T =
        withOpenReader(file) { reader ->
            block(
                PageRenderer { index, dpi, maxLongEdgePx ->
                    reader.draw { handle ->
                        val drawn = NativePdfReader.renderJpeg(handle, index, dpi, maxLongEdgePx, JPEG_QUALITY)
                        if (drawn.size == 3) RasterizedPage(drawn[0] as ByteArray, drawn[1] as Int, drawn[2] as Int) else null
                    }
                },
            )
        }

    /** As [withPages], for three-channel pictures: one reader for the whole of [block]. */
    override suspend fun <T> withRgbPages(file: File, block: suspend (RgbPageRenderer) -> T): T =
        withOpenReader(file) { reader ->
            block(
                RgbPageRenderer { index, dpi, maxLongEdgePx ->
                    reader.draw { handle ->
                        val drawn = NativePdfReader.renderRgb(handle, index, dpi, maxLongEdgePx)
                        if (drawn.size == 3) RgbPage(width = drawn[1] as Int, height = drawn[2] as Int, rgb = drawn[0] as ByteArray) else null
                    }
                },
            )
        }

    /** One reader held open across pages; [draw] runs one native draw at a time, on the IO dispatcher. */
    private inner class OpenReader(private val handle: Long) {
        val lock = Mutex()

        /** [drawOn] run on the reader, or null when the file could not be opened. */
        suspend fun <R> draw(drawOn: (Long) -> R?): R? =
            if (handle == 0L) null else lock.withLock { withContext(dispatchers.io) { drawOn(handle) } }
    }

    /** Opens [file] once for the whole of [block], and closes the reader when [block] ends, cancelled or not. */
    private suspend fun <T> withOpenReader(file: File, block: suspend (OpenReader) -> T): T {
        // Not cancellable, so a reader opened as the caller gives up still reaches the close below rather than leaking.
        val handle = withContext(dispatchers.io + NonCancellable) {
            val opened = runCatching { NativePdfReader.open(file.absolutePath) }.getOrDefault(0L)
            when {
                opened == 0L -> 0L
                NativePdfReader.isOpen(opened) -> opened
                else -> {
                    NativePdfReader.close(opened)
                    0L
                }
            }
        }
        val reader = OpenReader(handle)
        try {
            return block(reader)
        } finally {
            if (handle != 0L) withContext(dispatchers.io + NonCancellable) { reader.lock.withLock { NativePdfReader.close(handle) } }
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

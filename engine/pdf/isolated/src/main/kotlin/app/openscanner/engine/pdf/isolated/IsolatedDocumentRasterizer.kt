// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import android.graphics.Bitmap
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PageRenderer
import app.openscanner.engine.pdf.RasterizedPage
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Turns the pages of an imported PDF into pictures, with the parsing done in the isolated worker (phase 4.5, FR-SEC-013).
 *
 * An import is where a PDF from outside first meets the app: the file is copied in, and its pages are drawn to be scanned. Routing that
 * drawing through [IsolatedPdfEngine] means a hostile PDF stops the worker, and the import reports that page or file as failed, rather
 * than the app crashing in the middle of the import queue.
 *
 * The worker draws each page in tiles of at most [TILE_PX] pixels, and the tiles are joined here, so a large page never needs one
 * oversized shared-memory block. The output is the same JPEG the in-process rasterizer writes.
 */
class IsolatedDocumentRasterizer(
    private val engine: IsolatedPdfEngine,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DocumentRasterizer {
    override suspend fun pageCount(file: File): Int = withContext(dispatcher) {
        withDocument(file) { document -> document.pageCount } ?: 0
    }

    override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? =
        withContext(dispatcher) {
            withDocument(file) { document -> drawPage(document, index, dpi, maxLongEdgePx) }
        }

    /**
     * Keeps one worker document open for the whole of [block], so a loop over pages is one open and one close rather than one a
     * page. A file the worker cannot open renders every page as null, as [render] does.
     */
    override suspend fun <T> withPages(file: File, block: suspend (PageRenderer) -> T): T {
        // Opened without a context switch: a withContext that is cancelled as it returns would drop the opened document unclosed.
        val document = try {
            engine.open(PdfSource.FilePath(file))
        } catch (refused: PdfOpenException) {
            null
        }
        try {
            val lock = Mutex()
            return block(
                PageRenderer { index, dpi, maxLongEdgePx ->
                    if (document == null) {
                        null
                    } else {
                        withContext(dispatcher) { lock.withLock { drawPage(document, index, dpi, maxLongEdgePx) } }
                    }
                },
            )
        } finally {
            document?.close()
        }
    }

    private suspend fun drawPage(document: PdfDocument, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? {
        if (index !in 0 until document.pageCount) return null
        val size = document.pageSize(index)
        if (size.width <= 0f || size.height <= 0f) return null

        // The cap wins over the resolution, as the DocumentRasterizer contract says: a poster at 300 dpi is not a bitmap a phone holds.
        val pointScale = dpi / POINTS_PER_INCH
        val longEdge = maxOf(size.width, size.height) * pointScale
        val fit = if (longEdge > maxLongEdgePx) maxLongEdgePx / longEdge else 1f
        val scale = pointScale * fit
        val widthPx = (size.width * scale).roundToInt().coerceAtLeast(1)
        val heightPx = (size.height * scale).roundToInt().coerceAtLeast(1)

        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        try {
            var top = 0
            while (top < heightPx) {
                val tileHeight = min(TILE_PX, heightPx - top)
                var left = 0
                while (left < widthPx) {
                    val tileWidth = min(TILE_PX, widthPx - left)
                    val tile = document.renderTile(TileRequest(index, scale, left, top, tileWidth, tileHeight)) ?: return null
                    bitmap.setPixels(argbOf(tile), 0, tileWidth, left, top, tileWidth, tileHeight)
                    left += tileWidth
                }
                top += tileHeight
            }
            val out = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) return null
            return RasterizedPage(out.toByteArray(), widthPx, heightPx)
        } finally {
            bitmap.recycle()
        }
    }

    /** Opens [file] in the worker, runs [block] on it and closes it again. Null when the file cannot be opened. */
    private suspend fun <T> withDocument(file: File, block: suspend (PdfDocument) -> T?): T? {
        val document = try {
            engine.open(PdfSource.FilePath(file))
        } catch (refused: PdfOpenException) {
            return null
        }
        try {
            return block(document)
        } finally {
            document.close()
        }
    }

    companion object {
        /** The longest side of a worker tile, in pixels. Keeps every shared-memory block near 4 MB. */
        const val TILE_PX: Int = 1024

        /** An imported page is an original: it is encoded once, here, and the pipeline reads it from then on. Same as the in-process path. */
        const val JPEG_QUALITY: Int = 92

        private const val POINTS_PER_INCH = 72f

        /** RGBA, with the paper already white and opaque, to the ARGB ints a bitmap takes. */
        internal fun argbOf(tile: RenderedTile): IntArray {
            val rgba = tile.rgba
            return IntArray(tile.width * tile.height) { pixel ->
                val at = pixel * 4
                (0xFF shl 24) or
                    ((rgba[at].toInt() and 0xFF) shl 16) or
                    ((rgba[at + 1].toInt() and 0xFF) shl 8) or
                    (rgba[at + 2].toInt() and 0xFF)
            }
        }
    }
}

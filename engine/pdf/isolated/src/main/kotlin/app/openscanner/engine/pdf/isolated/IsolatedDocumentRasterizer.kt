// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.isolated

import android.graphics.Bitmap
import app.openscanner.engine.pdf.DocumentRasterizer
import app.openscanner.engine.pdf.PageRenderer
import app.openscanner.engine.pdf.RasterizedPage
import app.openscanner.engine.pdf.RgbPage
import app.openscanner.engine.pdf.RgbPageRasterizer
import app.openscanner.engine.pdf.RgbPageRenderer
import app.openscanner.engine.pdf.viewer.PdfDocument
import app.openscanner.engine.pdf.viewer.PdfOpenException
import app.openscanner.engine.pdf.viewer.PdfOpenFailure
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.PdfSource
import app.openscanner.engine.pdf.viewer.RenderedTile
import app.openscanner.engine.pdf.viewer.TileRequest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Turns the pages of a PDF into pictures, with the parsing done in the isolated worker (phase 4.5, FR-SEC-013).
 *
 * An import is where a PDF from outside first meets the app: the file is copied in, and its pages are drawn to be scanned. Routing that
 * drawing through [IsolatedPdfEngine] means a hostile PDF stops the worker, and the import reports that page or file as failed, rather
 * than the app crashing in the middle of the import queue. The archival conversions (PDF to pictures, PDF to Office) draw through the
 * same worker, as [RgbPageRasterizer], so no page of an untrusted file is parsed in the app's own process.
 *
 * The worker draws each page in tiles of at most [TILE_PX] pixels, and the tiles are joined here, so a large page never needs one
 * oversized shared-memory block. A page whose worker was lost while it was drawn is null, as a page that cannot be drawn is; the
 * next file opens a fresh worker (A4b-001).
 */
class IsolatedDocumentRasterizer(
    private val engine: IsolatedPdfEngine,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DocumentRasterizer, RgbPageRasterizer {
    override suspend fun pageCount(file: File): Int = withContext(dispatcher) {
        withDocument(file) { document -> document.pageCount } ?: 0
    }

    /**
     * Why [file] cannot be read as pages, or null when it can. [pageCount] answers 0 for all of these; a caller that has to say which
     * one (a password, or a damaged file) asks here (A5-019).
     */
    override suspend fun openFailure(file: File): PdfOpenFailure? = withContext(dispatcher) {
        try {
            engine.open(PdfSource.FilePath(file)).close()
            null
        } catch (refused: PdfOpenException) {
            refused.reason
        }
    }

    override suspend fun render(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? =
        withContext(dispatcher) {
            withDocument(file) { document -> drawPage(document, index, dpi, maxLongEdgePx) }
        }

    /** Page [index] as raw RGB, drawn in the worker and joined here (A4b-002). */
    override suspend fun renderRgb(file: File, index: Int, dpi: Int, maxLongEdgePx: Int): RgbPage? =
        withContext(dispatcher) {
            withDocument(file) { document -> drawRgb(document, index, dpi, maxLongEdgePx) }
        }

    /**
     * Keeps one worker document open for the whole of [block], so a loop over pages is one open and one close rather than one a
     * page. A file the worker cannot open renders every page as null, as [render] does.
     */
    override suspend fun <T> withPages(file: File, block: suspend (PageRenderer) -> T): T = withPages(file, null, block)

    /** As [withPages], for a file opened with [password] (R10c-011). */
    override suspend fun <T> withPages(file: File, password: String?, block: suspend (PageRenderer) -> T): T =
        withOpenDocument(file, password) { document ->
            val lock = Mutex()
            block(PageRenderer { index, dpi, maxLongEdgePx -> drawOn(document, lock) { drawPage(it, index, dpi, maxLongEdgePx) } })
        }

    /** As [withPages], for three-channel pictures: one worker document for the whole of [block]. */
    override suspend fun <T> withRgbPages(file: File, block: suspend (RgbPageRenderer) -> T): T =
        withOpenDocument(file) { document ->
            val lock = Mutex()
            block(RgbPageRenderer { index, dpi, maxLongEdgePx -> drawOn(document, lock) { drawRgb(it, index, dpi, maxLongEdgePx) } })
        }

    /** The page's size and the scale it is drawn at: the long side is capped at the limit, when there is one. */
    private class Frame(val widthPx: Int, val heightPx: Int, val scale: Float)

    /**
     * The frame for page [index], or null when the page is not in the document or has no size. [maxLongEdgePx] is the cap on the long
     * side; 0 means no cap (as [RgbPageRasterizer.renderRgb] says), and the cap wins over the resolution otherwise.
     */
    private suspend fun frameOf(document: PdfDocument, index: Int, dpi: Int, maxLongEdgePx: Int): Frame? {
        if (index !in 0 until document.pageCount) return null
        val size: PdfSize = document.pageSize(index)
        if (size.width <= 0f || size.height <= 0f) return null
        val pointScale = dpi / POINTS_PER_INCH
        val longEdge = maxOf(size.width, size.height) * pointScale
        val fit = if (maxLongEdgePx > 0 && longEdge > maxLongEdgePx) maxLongEdgePx / longEdge else 1f
        val scale = pointScale * fit
        return Frame(
            widthPx = (size.width * scale).roundToInt().coerceAtLeast(1),
            heightPx = (size.height * scale).roundToInt().coerceAtLeast(1),
            scale = scale,
        )
    }

    /** One picture: the page's tiles joined as a JPEG. Null when a tile is lost. */
    private suspend fun drawPage(document: PdfDocument, index: Int, dpi: Int, maxLongEdgePx: Int): RasterizedPage? =
        answerOrNull<RasterizedPage> {
            val frame = frameOf(document, index, dpi, maxLongEdgePx) ?: return@answerOrNull null
            // The page's size comes from the file, so a hostile one must not allocate its picture here: the same cap as the RGB path.
            if (frame.widthPx.toLong() * frame.heightPx * ARGB_BYTES_PER_PIXEL > MAX_RGB_BYTES) return@answerOrNull null
            val bitmap = Bitmap.createBitmap(frame.widthPx, frame.heightPx, Bitmap.Config.ARGB_8888)
            try {
                val drawn = forEachTile(document, index, frame) { tile, left, top ->
                    bitmap.setPixels(argbOf(tile), 0, tile.width, left, top, tile.width, tile.height)
                }
                if (!drawn) return@answerOrNull null
                val out = ByteArrayOutputStream()
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) return@answerOrNull null
                RasterizedPage(out.toByteArray(), frame.widthPx, frame.heightPx)
            } finally {
                bitmap.recycle()
            }
        }

    /** One page as three bytes a pixel: the tiles' RGBA written into one array. Null when a tile is lost or the picture is too large. */
    private suspend fun drawRgb(document: PdfDocument, index: Int, dpi: Int, maxLongEdgePx: Int): RgbPage? =
        answerOrNull<RgbPage> {
            val frame = frameOf(document, index, dpi, maxLongEdgePx) ?: return@answerOrNull null
            val bytes = frame.widthPx.toLong() * frame.heightPx * RgbPage.CHANNELS
            if (bytes > MAX_RGB_BYTES) return@answerOrNull null
            val rgb = ByteArray(bytes.toInt())
            val drawn = forEachTile(document, index, frame) { tile, left, top ->
                copyRgb(tile, rgb, left, top, frame.widthPx)
            }
            if (drawn) RgbPage(frame.widthPx, frame.heightPx, rgb) else null
        }

    /** Draws page [index] tile by tile at [frame], handing each tile to [take] with its top-left pixel. False when a tile is lost. */
    private suspend fun forEachTile(
        document: PdfDocument,
        index: Int,
        frame: Frame,
        take: (RenderedTile, left: Int, top: Int) -> Unit,
    ): Boolean {
        var top = 0
        while (top < frame.heightPx) {
            val tileHeight = min(TILE_PX, frame.heightPx - top)
            var left = 0
            while (left < frame.widthPx) {
                val tileWidth = min(TILE_PX, frame.widthPx - left)
                val tile = document.renderTile(TileRequest(index, frame.scale, left, top, tileWidth, tileHeight)) ?: return false
                take(tile, left, top)
                left += tileWidth
            }
            top += tileHeight
        }
        return true
    }

    /** Runs [draw] on [document], one draw at a time through [lock], on the rasterizer's dispatcher. Null when the file is not open. */
    private suspend fun <R> drawOn(document: PdfDocument?, lock: Mutex, draw: suspend (PdfDocument) -> R?): R? =
        if (document == null) null else withContext(dispatcher) { lock.withLock { draw(document) } }

    /**
     * Opens [file] in the worker, runs [block] with the document (null when the file cannot be opened) and closes it again, however
     * [block] ends. Opened on the rasterizer's dispatcher and not cancellable while it opens: a cancel as it returns would drop the
     * opened document unclosed.
     */
    private suspend fun <T> withOpenDocument(file: File, password: String? = null, block: suspend (PdfDocument?) -> T): T {
        val document = try {
            withContext(dispatcher + NonCancellable) { engine.open(PdfSource.FilePath(file), password) }
        } catch (refused: PdfOpenException) {
            null
        }
        try {
            return block(document)
        } finally {
            document?.close()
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

        /** The most RGB bytes one page may be drawn into (256 MB): a larger picture is refused rather than allocated. */
        const val MAX_RGB_BYTES: Long = 256L * 1024 * 1024

        private const val POINTS_PER_INCH = 72f

        /** Bytes a pixel takes in the ARGB bitmap a JPEG page is drawn into. */
        private const val ARGB_BYTES_PER_PIXEL: Long = 4L

        /**
         * Runs [draw] and answers null when the worker was lost during it: a lost worker is the same as a page that cannot be drawn.
         * A cancellation is not caught, so it still ends the caller.
         */
        private suspend fun <R> answerOrNull(draw: suspend () -> R?): R? = try {
            draw()
        } catch (lost: PdfOpenException) {
            null
        }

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

        /** Writes the RGB of [tile] into [rgb] at its place in a picture [pageWidthPx] pixels wide; the alpha channel is dropped. */
        internal fun copyRgb(tile: RenderedTile, rgb: ByteArray, left: Int, top: Int, pageWidthPx: Int) {
            val rgba = tile.rgba
            for (y in 0 until tile.height) {
                var from = y * tile.width * 4
                var to = ((top + y) * pageWidthPx + left) * RgbPage.CHANNELS
                repeat(tile.width) {
                    rgb[to] = rgba[from]
                    rgb[to + 1] = rgba[from + 1]
                    rgb[to + 2] = rgba[from + 2]
                    from += 4
                    to += RgbPage.CHANNELS
                }
            }
        }
    }
}

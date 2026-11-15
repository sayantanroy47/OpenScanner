// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer

import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException

/**
 * Finds the content of a page, so the trim view can show it without its margins (FR-VWR-012, non-destructive: the file is never
 * changed, and the view draws only the box found).
 *
 * The box is the smallest rectangle holding every pixel that is not paper-white, taken from a low-resolution render of the whole
 * page. A pixel is paper when each of its colour channels is within [threshold] of white, so a scan's faint grey background
 * counts as margin and a dark line counts as content. A blank page has no content box and is shown whole.
 */
object PdfTrim {
    /** How far a channel may fall below white and still be paper. */
    const val DEFAULT_THRESHOLD: Int = 24

    /** The render scale used to find the box: pixels per point. Coarse on purpose; the box needs edges, not detail. */
    const val DETECT_SCALE: Float = 0.5f

    /** Points of white kept around the content, so the box never cuts into a letter's edge. */
    const val PADDING_POINTS: Float = 6f

    /**
     * The content box of a page from its render: [rgba] holds [width] by [height] pixels, four bytes a pixel, rows from the top,
     * drawn at [scale] pixels per point. The result is in points from the page's top-left, clamped to the page, or null when the
     * page is blank or the render does not match its size.
     */
    fun contentBox(
        pageSize: PdfSize,
        rgba: ByteArray,
        width: Int,
        height: Int,
        scale: Float,
        threshold: Int = DEFAULT_THRESHOLD,
    ): PdfRect? {
        if (width <= 0 || height <= 0 || scale <= 0f) return null
        if (rgba.size != width * height * 4) return null
        var left = width
        var top = height
        var right = -1
        var bottom = -1
        for (y in 0 until height) {
            val row = y * width * 4
            for (x in 0 until width) {
                val at = row + x * 4
                if (isPaper(rgba, at, threshold)) continue
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
            }
        }
        if (right < 0) return null
        val pad = PADDING_POINTS
        return PdfRect(
            left = max(0f, left / scale - pad),
            top = max(0f, top / scale - pad),
            right = min(pageSize.width, (right + 1) / scale + pad),
            bottom = min(pageSize.height, (bottom + 1) / scale + pad),
        ).takeIf { !it.isEmpty }
    }

    /** Whether the pixel at [at] is paper: each colour channel is within [threshold] of white. Alpha is ignored. */
    internal fun isPaper(rgba: ByteArray, at: Int, threshold: Int): Boolean {
        for (channel in 0 until 3) {
            val value = rgba[at + channel].toInt() and 0xff
            if (255 - value > threshold) return false
        }
        return true
    }
}

/**
 * The content box of [page] of this document, found from a coarse render of the whole page ([PdfTrim.DETECT_SCALE]). Null when
 * the page is blank or cannot be drawn: such a page is shown whole. The viewer and the tools both find boxes this way.
 */
suspend fun PdfDocument.trimBoxOf(page: Int): PdfRect? {
    // Cancellation is passed on here too, as it is for the render below: a cancelled caller must not be shown a page as having no box.
    val size = try {
        pageSize(page)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failed: Exception) {
        return null
    }
    val scale = PdfTrim.DETECT_SCALE
    val width = kotlin.math.ceil(size.width * scale).toInt().coerceAtLeast(1)
    val height = kotlin.math.ceil(size.height * scale).toInt().coerceAtLeast(1)
    // A cancelled caller must see the cancellation, not a quiet "no box": runCatching would swallow it and the trim view
    // would be drawn for a page nobody is waiting on. Any other failure still shows the page whole.
    val tile = try {
        renderTile(TileRequest(page = page, scale = scale, left = 0, top = 0, width = width, height = height))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failed: Exception) {
        return null
    }
    if (tile == null) return null
    return PdfTrim.contentBox(size, tile.rgba, tile.width, tile.height, scale)
}

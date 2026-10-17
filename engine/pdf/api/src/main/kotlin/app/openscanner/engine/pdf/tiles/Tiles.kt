// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.tiles

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The render resolutions a tile can be drawn at (M3 3.1, FR-VWR-001).
 *
 * Level `n` draws a page at `2^(n/2) / 16` pixels per point. Each level is √2 times the one before, so a pinch that lands
 * between two levels is drawn from the nearer one and stretched by at most about 41 %, and small changes of zoom reuse the
 * tiles already drawn.
 */
object RenderLevels {
    const val MIN_LEVEL: Int = 0

    /** 64 pixels per point: 3200 % of the 2 pixels a point a phone shows at fit-width, which is past the 1600 % the viewer allows. */
    const val MAX_LEVEL: Int = 20

    fun scaleOf(level: Int): Float = 2f.pow(level / 2f) / 16f

    /** The coarsest level whose scale is at least [scale], clamped to the range the viewer draws. */
    fun levelFor(scale: Float): Int {
        if (scale.isNaN() || scale <= 0f) return MIN_LEVEL
        val level = ceil(2.0 * log2(scale.toDouble() * 16.0)).toInt()
        return level.coerceIn(MIN_LEVEL, MAX_LEVEL)
    }

    /**
     * The finest level at which the page's longest side is at most [maxEdgePx] pixels: the whole-page preview drawn first, so
     * a page shows something at once.
     */
    fun previewLevel(longestSidePt: Float, maxEdgePx: Int): Int {
        if (longestSidePt <= 0f) return MIN_LEVEL
        var level = MIN_LEVEL
        while (level < MAX_LEVEL && scaleOf(level + 1) * longestSidePt <= maxEdgePx) level++
        return level
    }
}

/**
 * One tile: a page at a render level, and its column and row in the tile grid. A tile with a negative [column] is the whole
 * page at that level, the preview drawn before the tiles it stands in for.
 */
data class TileKey(
    val page: Int,
    val level: Int,
    val column: Int,
    val row: Int,
) {
    val isPreview: Boolean get() = column < 0

    companion object {
        fun preview(page: Int, level: Int): TileKey = TileKey(page, level, -1, -1)
    }
}

/** A rectangle in pixels of a page at some level: left, top, right and bottom. */
data class PixelBounds(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val centreX: Float get() = (left + right) / 2f
    val centreY: Float get() = (top + bottom) / 2f
}

/** Which tiles make up a page, and which of them the viewport needs (M3 3.1). */
object TileGrid {
    /** The tile edge at a level: 512 pixels where a page is drawn at up to two pixels a point, 256 where it is drawn larger. */
    fun tileSizeFor(level: Int): Int = if (RenderLevels.scaleOf(level) <= 2f) LARGE_TILE else SMALL_TILE

    /**
     * The tiles of [page] at [level] that overlap [visible], given in the pixels of the page at that level. Tiles come nearest
     * the middle of the visible area first, so what the person is looking at fills before what is off to the side. Nothing is
     * returned when the visible area is off the page.
     */
    fun visibleTiles(
        page: Int,
        level: Int,
        pageWidthPx: Float,
        pageHeightPx: Float,
        visible: PixelBounds,
    ): List<TileKey> {
        if (pageWidthPx <= 0f || pageHeightPx <= 0f) return emptyList()
        val clipped = PixelBounds(
            left = max(0f, visible.left),
            top = max(0f, visible.top),
            right = min(pageWidthPx, visible.right),
            bottom = min(pageHeightPx, visible.bottom),
        )
        if (clipped.right <= clipped.left || clipped.bottom <= clipped.top) return emptyList()
        val tile = tileSizeFor(level)
        val columns = ceil(pageWidthPx / tile).toInt().coerceAtLeast(1)
        val rows = ceil(pageHeightPx / tile).toInt().coerceAtLeast(1)
        val firstColumn = floor(clipped.left / tile).toInt().coerceIn(0, columns - 1)
        val lastColumn = floor((clipped.right - EPSILON) / tile).toInt().coerceIn(firstColumn, columns - 1)
        val firstRow = floor(clipped.top / tile).toInt().coerceIn(0, rows - 1)
        val lastRow = floor((clipped.bottom - EPSILON) / tile).toInt().coerceIn(firstRow, rows - 1)
        val centreX = clipped.centreX
        val centreY = clipped.centreY
        val keys = ArrayList<TileKey>((lastColumn - firstColumn + 1) * (lastRow - firstRow + 1))
        for (row in firstRow..lastRow) {
            for (column in firstColumn..lastColumn) {
                keys += TileKey(page, level, column, row)
            }
        }
        return keys.sortedBy { key ->
            val tileCentreX = (key.column + 0.5f) * tile
            val tileCentreY = (key.row + 0.5f) * tile
            abs(tileCentreX - centreX) + abs(tileCentreY - centreY)
        }
    }

    /** The tile's bounds in its own level's pixels, clipped to the page. */
    fun boundsOf(key: TileKey, pageWidthPx: Float, pageHeightPx: Float): PixelBounds {
        if (key.isPreview) return PixelBounds(0f, 0f, pageWidthPx, pageHeightPx)
        val tile = tileSizeFor(key.level).toFloat()
        val left = key.column * tile
        val top = key.row * tile
        return PixelBounds(left, top, min(pageWidthPx, left + tile), min(pageHeightPx, top + tile))
    }

    /**
     * The tile of [toLevel] that covers the same part of the page as [key]. Used to draw a coarser tile, stretched, while the
     * one at the right level is being rendered, so zooming never shows a blank. [toLevel] must not be finer than the key's level.
     */
    fun coveringTile(key: TileKey, toLevel: Int): TileKey {
        require(toLevel <= key.level) { "A covering tile is coarser than the tile it covers" }
        if (key.isPreview) return TileKey.preview(key.page, toLevel)
        val fromTile = tileSizeFor(key.level).toFloat()
        val toTile = tileSizeFor(toLevel).toFloat()
        val ratio = RenderLevels.scaleOf(toLevel) / RenderLevels.scaleOf(key.level)
        val column = floor(key.column * fromTile * ratio / toTile).toInt()
        val row = floor(key.row * fromTile * ratio / toTile).toInt()
        return TileKey(key.page, toLevel, max(0, column), max(0, row))
    }

    /** The bounds of [key] in the pixels of [level], so a coarser tile can be stretched to where a finer one belongs. */
    fun boundsAtLevel(key: TileKey, pageWidthPx: Float, pageHeightPx: Float, level: Int): PixelBounds {
        val ratio = RenderLevels.scaleOf(level) / RenderLevels.scaleOf(key.level)
        val b = boundsOf(key, pageWidthPx, pageHeightPx)
        return PixelBounds(b.left * ratio, b.top * ratio, b.right * ratio, b.bottom * ratio)
    }

    const val SMALL_TILE: Int = 256
    const val LARGE_TILE: Int = 512

    private const val EPSILON = 1e-3f
}

/**
 * Keeps a bounded number of tile renders in flight and decides which of them to start and which to abandon when the viewport
 * moves (M3 3.1: tiles that scroll out of view are cancelled).
 *
 * The caller states what it wants now, in priority order, and what it already has. The plan says which wanted tiles to start
 * (the first ones, up to the limit) and which running tiles to cancel because nothing wants them any more. The caller reports
 * back with [finished] when a tile completes, fails or is cancelled. Not thread-safe: one owner calls it from one thread.
 */
class TileScheduler(private val maxInFlight: Int) {
    init {
        require(maxInFlight > 0) { "A scheduler runs at least one tile" }
    }

    private val running = LinkedHashSet<TileKey>()

    /** The tiles started and not yet finished. */
    val inFlight: Set<TileKey> get() = running.toSet()

    fun plan(wanted: List<TileKey>, ready: Set<TileKey>): Plan {
        val wantedSet = wanted.toHashSet()
        val cancel = running.filter { it !in wantedSet }
        running.removeAll(cancel.toSet())
        val start = ArrayList<TileKey>()
        for (key in wanted) {
            if (running.size >= maxInFlight) break
            if (key in ready || key in running) continue
            running += key
            start += key
        }
        return Plan(start = start, cancel = cancel)
    }

    /** Tells the scheduler that [key] is no longer running, whatever the reason. */
    fun finished(key: TileKey) {
        running.remove(key)
    }

    /** Forgets every running tile, for example when the document closes. */
    fun clear(): List<TileKey> {
        val all = running.toList()
        running.clear()
        return all
    }

    data class Plan(
        val start: List<TileKey>,
        val cancel: List<TileKey>,
    )
}

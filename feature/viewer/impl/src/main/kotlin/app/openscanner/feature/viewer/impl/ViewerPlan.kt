// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.engine.pdf.tiles.PixelBounds
import app.openscanner.engine.pdf.tiles.RenderLevels
import app.openscanner.engine.pdf.tiles.TileGrid
import app.openscanner.engine.pdf.tiles.TileKey
import app.openscanner.engine.pdf.viewer.PdfSize
import app.openscanner.engine.pdf.viewer.SearchHit
import kotlin.math.max
import kotlin.math.min

/** Which tiles the viewport needs, and which images stand in for the ones not yet drawn (M3 3.1, FR-VWR-001). */
internal object ViewerPlan {
    /** The longest edge of a page's preview: the picture drawn first, while the tiles are on their way. */
    const val PREVIEW_EDGE_PX: Int = 640

    /** The longest edge of a thumbnail in the thumbnails panel. */
    const val THUMBNAIL_EDGE_PX: Int = 240

    /** The most tiles asked for at once, so a fast scroll does not queue hundreds of renders behind the one on screen. */
    const val MAX_WANTED: Int = 24

    /** A piece of a page to draw: an image ([source]), the part of it to use ([src]) and where to draw it ([dst]). */
    data class Piece(val source: TileKey, val src: PixelBounds, val dst: PixelBounds)

    /**
     * The index of the first hit on [page] or after it, in [hits]. The hits come in document order, so the hits of one page are the run
     * from this index while their page is [page]; a page with none gives the index of the next hit. Found by binary search, since a
     * common word in a long document has thousands of hits and every page is drawn on every frame.
     */
    fun firstHitOn(hits: List<SearchHit>, page: Int): Int {
        var low = 0
        var high = hits.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (hits[middle].page < page) low = middle + 1 else high = middle
        }
        return low
    }

    /** The page's preview level for thumbnails and previews, for a page of [size] whose longest edge is at most [edgePx]. */
    fun previewLevel(size: PdfSize, edgePx: Int): Int = RenderLevels.previewLevel(max(size.width, size.height), edgePx)

    /**
     * The tiles to ask for: the preview of each visible page that has none yet, then the tiles on screen that are not ready,
     * nearest the middle of the viewport first. [ready] says which tiles already exist.
     */
    fun wanted(
        layout: ViewerLayout,
        sizeOf: (Int) -> PdfSize,
        scroll: Scroll,
        viewportWidth: Float,
        viewportHeight: Float,
        ready: (TileKey) -> Boolean,
    ): List<TileKey> {
        val left = scroll.x
        val top = scroll.y
        val right = left + viewportWidth
        val bottom = top + viewportHeight
        val centreX = left + viewportWidth / 2f
        val centreY = top + viewportHeight / 2f
        val visible = layout.framesIn(left, top, right, bottom).sortedBy { frame ->
            val dx = frame.centreX - centreX
            val dy = frame.centreY - centreY
            dx * dx + dy * dy
        }
        val level = RenderLevels.levelFor(layout.pixelsPerPoint)
        val scale = RenderLevels.scaleOf(level)
        val previews = visible
            .map { frame -> TileKey.preview(frame.page, previewLevel(sizeOf(frame.page), PREVIEW_EDGE_PX)) }
            .filterNot(ready)
        val tiles = visible.flatMap { frame ->
            val size = sizeOf(frame.page)
            val pageWidth = TileRenderer.pixelsOf(size.width, scale).toFloat()
            val pageHeight = TileRenderer.pixelsOf(size.height, scale).toFloat()
            val ratio = scale / layout.pixelsPerPoint
            val bounds = PixelBounds(
                left = (left - frame.left) * ratio,
                top = (top - frame.top) * ratio,
                right = (right - frame.left) * ratio,
                bottom = (bottom - frame.top) * ratio,
            )
            TileGrid.visibleTiles(frame.page, level, pageWidth, pageHeight, bounds).filterNot(ready)
        }
        return (previews + tiles).distinct().take(MAX_WANTED)
    }

    /**
     * What to draw for one page, in content pixels: for each tile on screen at the current level, the tile itself when it
     * exists, else the nearest coarser image that covers it, else the page's preview. Pieces come in the order they must be drawn:
     * coarse images first, so the sharp ones are drawn over them.
     */
    fun pieces(
        layout: ViewerLayout,
        sizeOf: (Int) -> PdfSize,
        frame: PageFrame,
        scroll: Scroll,
        viewportWidth: Float,
        viewportHeight: Float,
        held: Set<TileKey>,
    ): List<Piece> {
        val size = sizeOf(frame.page)
        val level = RenderLevels.levelFor(layout.pixelsPerPoint)
        val preview = TileKey.preview(frame.page, previewLevel(size, PREVIEW_EDGE_PX))
        // Content pixels to the pixels of this level: a point is `pixelsPerPoint` content pixels and `scaleOf(level)` level pixels.
        val ratio = RenderLevels.scaleOf(level) / layout.pixelsPerPoint
        val visible = PixelBounds(
            left = (scroll.x - frame.left) * ratio,
            top = (scroll.y - frame.top) * ratio,
            right = (scroll.x + viewportWidth - frame.left) * ratio,
            bottom = (scroll.y + viewportHeight - frame.top) * ratio,
        )
        val pageWidth = TileRenderer.pixelsOf(size.width, RenderLevels.scaleOf(level)).toFloat()
        val pageHeight = TileRenderer.pixelsOf(size.height, RenderLevels.scaleOf(level)).toFloat()
        val onScreen = TileGrid.visibleTiles(frame.page, level, pageWidth, pageHeight, visible)
        val pieces = ArrayList<Piece>()
        if (preview in held) pieces += Piece(preview, wholeOf(preview, size, preview.level), frameBounds(frame))
        for (key in onScreen) {
            val dst = tileDestination(key, frame, layout.pixelsPerPoint, size)
            if (key in held) {
                pieces += Piece(key, wholeOf(key, size, key.level), dst)
                continue
            }
            // Nothing at this level yet: the nearest coarser image that covers the tile stands in, stretched; the page's
            // preview is the last resort.
            val stand = (level - 1 downTo preview.level)
                .map { TileGrid.coveringTile(key, it) }
                .firstOrNull { it in held }
                ?: preview.takeIf { it in held }
            if (stand != null) pieces += Piece(stand, insideCover(key, stand, size), dst)
        }
        return pieces
    }

    /** The page's rectangle in content pixels. */
    private fun frameBounds(frame: PageFrame): PixelBounds = PixelBounds(frame.left, frame.top, frame.right, frame.bottom)

    /** The area of an image in its own pixels: a whole preview, or one tile clipped to its page. */
    private fun wholeOf(key: TileKey, size: PdfSize, level: Int): PixelBounds {
        val scale = RenderLevels.scaleOf(level)
        val w = TileRenderer.pixelsOf(size.width, scale).toFloat()
        val h = TileRenderer.pixelsOf(size.height, scale).toFloat()
        return TileGrid.boundsOf(key, w, h)
    }

    /** Where a tile at its own level lands on the page, in content pixels. */
    private fun tileDestination(key: TileKey, frame: PageFrame, pixelsPerPoint: Float, size: PdfSize): PixelBounds {
        val scale = RenderLevels.scaleOf(key.level)
        val w = TileRenderer.pixelsOf(size.width, scale).toFloat()
        val h = TileRenderer.pixelsOf(size.height, scale).toFloat()
        val b = TileGrid.boundsOf(key, w, h)
        val factor = pixelsPerPoint / scale
        return PixelBounds(
            left = frame.left + b.left * factor,
            top = frame.top + b.top * factor,
            right = frame.left + b.right * factor,
            bottom = frame.top + b.bottom * factor,
        )
    }

    /** The part of a coarser [cover] image that [key] occupies, in the cover's pixels. */
    private fun insideCover(key: TileKey, cover: TileKey, size: PdfSize): PixelBounds {
        val keyAtCover = TileGrid.boundsAtLevel(
            key,
            TileRenderer.pixelsOf(size.width, RenderLevels.scaleOf(key.level)).toFloat(),
            TileRenderer.pixelsOf(size.height, RenderLevels.scaleOf(key.level)).toFloat(),
            cover.level,
        )
        val coverBounds = wholeOf(cover, size, cover.level)
        return PixelBounds(
            left = max(0f, keyAtCover.left - coverBounds.left),
            top = max(0f, keyAtCover.top - coverBounds.top),
            right = min(coverBounds.width(), keyAtCover.right - coverBounds.left),
            bottom = min(coverBounds.height(), keyAtCover.bottom - coverBounds.top),
        )
    }

    private fun PixelBounds.width(): Float = right - left

    private fun PixelBounds.height(): Float = bottom - top
}

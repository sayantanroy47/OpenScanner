// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.viewer.impl

import app.openscanner.core.model.PdfViewMode
import app.openscanner.engine.pdf.viewer.PdfSize
import kotlin.math.max
import kotlin.math.min

/** A page's place in the scrollable content, in pixels: its left and top edge, and its size on screen. */
data class PageFrame(
    val page: Int,
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
    val centreX: Float get() = left + width / 2f
    val centreY: Float get() = top + height / 2f

    fun contains(x: Float, y: Float): Boolean = x >= left && x < right && y >= top && y < bottom
}

/**
 * Where every page of a PDF sits in the content the viewer scrolls over (M3 3.1, FR-VWR-002).
 *
 * The content is in pixels. Every page is drawn at one scale, [pixelsPerPoint], which is the viewport's width at 100 % zoom
 * divided by the width of the first page, so the pages of one document keep their sizes relative to each other. A page whose
 * size is not known yet is taken as the first page's, so the layout can be made before every page has been read and is
 * corrected as the sizes arrive.
 *
 * - [PdfViewMode.CONTINUOUS]: pages run down the content, centred across it.
 * - [PdfViewMode.SINGLE_PAGE]: each page has a slot one viewport wide (wider when zoomed past its width), and the slots run
 *   across; the viewer turns the page by scrolling sideways.
 * - [PdfViewMode.SPREAD]: pages sit in rows of two, 1 with 2, 3 with 4, as in a two-page view. With [coverAlone] the first page
 *   sits by itself on the right, as a book's cover does, and the pairs start from page 2.
 */
class ViewerLayout private constructor(
    val mode: PdfViewMode,
    val frames: List<PageFrame>,
    val pixelsPerPoint: Float,
    val contentWidth: Float,
    val contentHeight: Float,
) {
    /** The frames that overlap the rectangle from ([left], [top]) to ([right], [bottom]), in content pixels. */
    fun framesIn(left: Float, top: Float, right: Float, bottom: Float): List<PageFrame> =
        frames.filter { it.right > left && it.left < right && it.bottom > top && it.top < bottom }

    /** The frame under the content point (x, y), or null when the point is in the margin. */
    fun frameAt(x: Float, y: Float): PageFrame? = frames.firstOrNull { it.contains(x, y) }

    /** The frame of [page], or null when the layout does not place it. */
    fun frameOf(page: Int): PageFrame? = frames.firstOrNull { it.page == page }

    /**
     * The content point (x, y) as a place on the nearest page: the page, and where the point sits on it as fractions of the page's
     * width and height. A point in the gap beside a page takes that page with fractions outside 0 to 1, so it still lands in the
     * same place after a zoom. Null when the layout has no pages.
     */
    fun pagePointAt(x: Float, y: Float): PagePoint? {
        val frame = frames.minByOrNull { frame ->
            val dx = max(max(frame.left - x, 0f), x - frame.right)
            val dy = max(max(frame.top - y, 0f), y - frame.bottom)
            dx * dx + dy * dy
        } ?: return null
        if (frame.width <= 0f || frame.height <= 0f) return null
        return PagePoint(frame.page, (x - frame.left) / frame.width, (y - frame.top) / frame.height)
    }

    /**
     * The scroll that puts [point] under the focus ([focusX], [focusY]) on the viewport, in this layout. The scroll is kept inside the
     * content. Null when the layout does not place the point's page.
     */
    fun scrollKeeping(point: PagePoint, focusX: Float, focusY: Float, viewportWidth: Float, viewportHeight: Float): Scroll? {
        val frame = frameOf(point.page) ?: return null
        val x = frame.left + point.fx * frame.width
        val y = frame.top + point.fy * frame.height
        return Scroll(x - focusX, y - focusY).clamped(this, viewportWidth, viewportHeight)
    }

    /** The page whose middle is nearest the point (centreX, centreY): the page the person is reading. */
    fun currentPage(centreX: Float, centreY: Float): Int? =
        frames.minByOrNull { frame ->
            val dx = frame.centreX - centreX
            val dy = frame.centreY - centreY
            dx * dx + dy * dy
        }?.page

    /**
     * The scroll that puts [page] at the top of the viewport (continuous and spread) or in its middle (single page), moved
     * [fraction] of the way down the page, and kept inside the content. An unknown page leaves the scroll at the top.
     */
    fun scrollTo(page: Int, fraction: Float, viewportWidth: Float, viewportHeight: Float): Scroll {
        val frame = frames.getOrNull(page) ?: return Scroll(0f, 0f).clamped(this, viewportWidth, viewportHeight)
        val raw = when (mode) {
            PdfViewMode.CONTINUOUS, PdfViewMode.SPREAD -> Scroll(
                x = frame.centreX - viewportWidth / 2f,
                y = frame.top + frame.height * fraction.coerceIn(0f, 1f),
            )

            PdfViewMode.SINGLE_PAGE -> Scroll(
                x = frame.centreX - viewportWidth / 2f,
                y = frame.centreY - viewportHeight / 2f,
            )
        }
        return raw.clamped(this, viewportWidth, viewportHeight)
    }

    /** Where a scroll is, as a page and how far down it: the position the history records. Null for no pages. */
    fun positionOf(scroll: Scroll, viewportWidth: Float, viewportHeight: Float): ViewerPosition? {
        val page = currentPage(scroll.x + viewportWidth / 2f, scroll.y + viewportHeight / 2f) ?: return null
        val frame = frames[page]
        val fraction = if (frame.height <= 0f) 0f else ((scroll.y - frame.top) / frame.height).coerceIn(0f, 1f)
        return ViewerPosition(page = page, fraction = fraction)
    }

    companion object {
        /** The gap between pages, and the margin around the content, in pixels. */
        const val GAP_PX: Float = 16f

        /** The size of a page when nothing is known, a US Letter page in points. */
        private val FALLBACK = PdfSize(612f, 792f)

        /**
         * Lays out [pageCount] pages in [mode]. [sizeOf] gives a page's size in points, or null while it is not known. [zoom] is
         * 1 at fit-width. [coverAlone] only matters in spread: it puts the first page alone on the right. A document with no
         * pages, or a viewport with no width, has no frames.
         */
        fun build(
            mode: PdfViewMode,
            pageCount: Int,
            sizeOf: (Int) -> PdfSize?,
            viewportWidth: Float,
            viewportHeight: Float,
            zoom: Float,
            coverAlone: Boolean = false,
        ): ViewerLayout {
            if (pageCount <= 0 || viewportWidth <= 0f) {
                return ViewerLayout(mode, emptyList(), 1f, max(0f, viewportWidth), max(0f, viewportHeight))
            }
            val reference = sizeOf(0)?.takeIf { it.width > 0f } ?: FALLBACK
            val size = { page: Int -> sizeOf(page)?.takeIf { it.width > 0f && it.height > 0f } ?: reference }
            // Continuous pages keep their gutter on both sides at every zoom, so fit-width is the viewport less the two gutters
            // (A7-010). Single page and spread lay out their own gaps and keep the full viewport.
            val scale = when (mode) {
                PdfViewMode.CONTINUOUS -> max(1f, viewportWidth - 2 * GAP_PX) * zoom / reference.width
                else -> viewportWidth * zoom / reference.width
            }
            return when (mode) {
                PdfViewMode.CONTINUOUS -> continuous(pageCount, size, scale, viewportWidth, viewportHeight)
                PdfViewMode.SINGLE_PAGE -> singlePage(pageCount, size, scale, viewportWidth, viewportHeight)
                PdfViewMode.SPREAD -> spread(pageCount, size, reference, viewportWidth, viewportHeight, zoom, coverAlone)
            }
        }

        private fun continuous(
            pageCount: Int,
            size: (Int) -> PdfSize,
            scale: Float,
            viewportWidth: Float,
            viewportHeight: Float,
        ): ViewerLayout {
            val margin = GAP_PX
            val widest = (0 until pageCount).maxOf { size(it).width * scale }
            val contentWidth = max(viewportWidth, widest + 2 * margin)
            val frames = ArrayList<PageFrame>(pageCount)
            var top = margin
            for (page in 0 until pageCount) {
                val s = size(page)
                val width = s.width * scale
                val height = s.height * scale
                frames += PageFrame(page, left = (contentWidth - width) / 2f, top = top, width = width, height = height)
                top += height + GAP_PX
            }
            val naturalHeight = top - GAP_PX + margin
            return finish(PdfViewMode.CONTINUOUS, frames, scale, contentWidth, naturalHeight, viewportHeight)
        }

        private fun singlePage(
            pageCount: Int,
            size: (Int) -> PdfSize,
            scale: Float,
            viewportWidth: Float,
            viewportHeight: Float,
        ): ViewerLayout {
            val margin = GAP_PX
            val widths = (0 until pageCount).map { size(it).width * scale }
            val heights = (0 until pageCount).map { size(it).height * scale }
            val tallest = heights.max()
            val contentHeight = max(viewportHeight, tallest + 2 * margin)
            val frames = ArrayList<PageFrame>(pageCount)
            var slotLeft = 0f
            for (page in 0 until pageCount) {
                val slot = max(viewportWidth, widths[page])
                frames += PageFrame(
                    page,
                    left = slotLeft + (slot - widths[page]) / 2f,
                    // Vertically centred in the content, so a short page does not hang at the top.
                    top = (contentHeight - heights[page]) / 2f,
                    width = widths[page],
                    height = heights[page],
                )
                slotLeft += slot + GAP_PX
            }
            val contentWidth = max(viewportWidth, slotLeft - GAP_PX)
            return ViewerLayout(PdfViewMode.SINGLE_PAGE, frames, scale, contentWidth, contentHeight)
        }

        private fun spread(
            pageCount: Int,
            size: (Int) -> PdfSize,
            reference: PdfSize,
            viewportWidth: Float,
            viewportHeight: Float,
            zoom: Float,
            coverAlone: Boolean,
        ): ViewerLayout {
            // At 100 % two pages and the gap between them, inside the margins, fill the viewport: the scale comes from two
            // reference widths, not one.
            val spreadScale = max(1f, viewportWidth - 3 * GAP_PX) * zoom / (2f * reference.width)
            val margin = GAP_PX
            val frames = ArrayList<PageFrame>(pageCount)
            var top = margin
            var next = 0
            while (next < pageCount) {
                // Pages pair up from the first: 1 with 2, 3 with 4, and an odd last page sits alone on the left. With the cover
                // alone, the first page is a row of its own on the right, and the pairs start from page 2.
                val coverRow = coverAlone && next == 0
                val row = if (coverRow) listOf(0) else listOf(next, next + 1).filter { it < pageCount }
                val sizes = row.map { size(it) }
                val rowHeight = sizes.maxOf { it.height * spreadScale }
                row.forEachIndexed { index, page ->
                    val width = sizes[index].width * spreadScale
                    val height = sizes[index].height * spreadScale
                    // A left page ends at the gap, a right page starts after it; the cover, alone, is placed on the right.
                    val left = if (index == 0 && !coverRow) -GAP_PX / 2f - width else GAP_PX / 2f
                    frames += PageFrame(page, left = left, top = top + (rowHeight - height) / 2f, width = width, height = height)
                }
                top += rowHeight + GAP_PX
                next = if (coverRow) 1 else next + 2
            }
            // The spread's bounding box is centred in the content, which is at least the viewport wide.
            val minLeft = frames.minOf { it.left }
            val maxRight = frames.maxOf { it.right }
            val bounding = maxRight - minLeft
            val contentWidth = max(viewportWidth, bounding + 2 * margin)
            val shift = (contentWidth - bounding) / 2f - minLeft
            val centred = frames.map { it.copy(left = it.left + shift) }
            val naturalHeight = top - GAP_PX + margin
            return finish(PdfViewMode.SPREAD, centred, spreadScale, contentWidth, naturalHeight, viewportHeight)
        }

        /** Centres the content vertically when it is shorter than the viewport, and records the content's size. */
        private fun finish(
            mode: PdfViewMode,
            frames: List<PageFrame>,
            scale: Float,
            contentWidth: Float,
            naturalHeight: Float,
            viewportHeight: Float,
        ): ViewerLayout {
            val shift = max(0f, (viewportHeight - naturalHeight) / 2f)
            val shifted = if (shift == 0f) frames else frames.map { it.copy(top = it.top + shift) }
            return ViewerLayout(mode, shifted, scale, contentWidth, max(viewportHeight, naturalHeight))
        }
    }
}

/** A scroll offset in content pixels: how far the viewport is from the content's top-left corner. */
data class Scroll(val x: Float, val y: Float) {
    /** The offset kept inside the content: never past its edges, and zero along an axis the content does not fill. */
    fun clamped(layout: ViewerLayout, viewportWidth: Float, viewportHeight: Float): Scroll = Scroll(
        x = clampAxis(x, layout.contentWidth, viewportWidth),
        y = clampAxis(y, layout.contentHeight, viewportHeight),
    )

    private companion object {
        fun clampAxis(value: Float, content: Float, viewport: Float): Float {
            if (content <= viewport) return 0f
            return value.coerceIn(0f, content - viewport)
        }
    }
}

/** A place in the document: a page, and how far down it from 0 at its top to 1 at its foot. */
data class ViewerPosition(val page: Int, val fraction: Float)

/**
 * A point of the content held as a place on a page: the page, and the point's offset across and down it as fractions of the page's
 * size. A zoom keeps the place, where a content pixel would drift: the gaps between pages do not scale with the zoom.
 */
data class PagePoint(val page: Int, val fx: Float, val fy: Float)

/** Zoom limits and the arithmetic that keeps the point under a finger where it is (FR-VWR-001: 25 % to 1600 %). */
object ViewerZoom {
    /** Zoom is a factor of fit-width: 1 is 100 %, 0.25 is 25 %, 16 is 1600 %. */
    const val MIN: Float = 0.25f
    const val MAX: Float = 16f

    /** The zoom a double tap goes to from fit-width: a reading size, not the largest. */
    const val DOUBLE_TAP: Float = 2.5f

    fun clamp(zoom: Float): Float = if (zoom.isNaN()) 1f else zoom.coerceIn(MIN, MAX)

    /**
     * The zoom at which a whole page is in the viewport (A7a-D01): its height fills the viewport's height, and it is never wider
     * than fit-width. A page that is shorter than the viewport at fit-width is whole already, so that is 1. [pixelsPerPoint] is the
     * scale the layout draws at now, at [zoom]; the scale at fit-width is found from the two. Null when a size is not known.
     */
    fun fitPage(viewportHeight: Float, pageHeight: Float, pixelsPerPoint: Float, zoom: Float): Float? {
        if (viewportHeight <= 0f || pageHeight <= 0f || pixelsPerPoint <= 0f || zoom <= 0f) return null
        val fitWidthScale = pixelsPerPoint / zoom
        return clamp(min(1f, viewportHeight / (pageHeight * fitWidthScale)))
    }

    fun percent(zoom: Float): Int = (zoom * 100f).toInt()

    /**
     * The scroll that keeps the content point under the focus where it was, when the zoom changes from [from] to [to]. The
     * content scales with the zoom, so that point's distance from the content's top-left scales with it.
     */
    fun keepFocus(scroll: Scroll, focusX: Float, focusY: Float, from: Float, to: Float): Scroll {
        if (from <= 0f) return scroll
        val ratio = to / from
        return Scroll(
            x = (scroll.x + focusX) * ratio - focusX,
            y = (scroll.y + focusY) * ratio - focusY,
        )
    }

    /** The zoom a double tap moves to: back to fit-width when already zoomed in, the reading size otherwise. */
    fun afterDoubleTap(zoom: Float): Float = if (zoom > 1.01f) 1f else DOUBLE_TAP
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui.viewer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.model.DocumentId

/**
 * A layer drawn over the pages of an open PDF (M3 3.4 signatures; the annotation layer of 3.3 is the same kind of thing).
 *
 * The viewer owns the pages, the zoom and the scroll. A layer does not: it asks the [ViewerOverlayContext] where a page is on the
 * screen and how many pixels a point is, and draws what it has to draw there. The layer sits above the pages and below the
 * viewer's own chrome, so its controls never cover the bars, and it handles only the touches it claims: a touch it does not use
 * falls through to the pages beneath.
 *
 * Contributions are collected with Metro (`@ContributesIntoSet`), so a feature adds its layer without the viewer naming it.
 */
interface ViewerPageOverlay {
    /** Draws the layer for the open document described by [context]. [modifier] fills the viewer's area. */
    @Composable
    fun Overlay(context: ViewerOverlayContext, modifier: Modifier)
}

/**
 * The viewer, as an overlay sees it at this moment: which document, how far it has been zoomed, and where each page is.
 *
 * Pages are numbered from zero. [pageOrigin] is the screen position of a page's top-left corner, and it is given even when the page
 * is off the screen, so an overlay can test the bounds itself. It is null only when the viewer has not laid the page out yet.
 */
@Stable
class ViewerOverlayContext(
    val documentId: DocumentId,
    val pageCount: Int,
    val currentPage: Int,
    val pixelsPerPoint: Float,
    /** The glass the viewer's pages are drawn into, so a layer's own glass surfaces blur the same pages as the viewer's bars. */
    val glass: GlassState,
    /**
     * True while another mode owns the pages (annotate mode, M3 3.3). A suspended layer draws nothing, takes no touches and closes any
     * sheet it has open, so two page modes never run at once.
     */
    val suspended: Boolean = false,
    private val origins: (Int) -> Offset?,
    private val sizes: (Int) -> ViewerPageSize?,
) {
    /** The screen position of the top-left corner of [page], or null when the page has no layout yet. */
    fun pageOrigin(page: Int): Offset? = origins(page)

    /** The size of [page] in points, or null while it is being read. */
    fun pageSize(page: Int): ViewerPageSize? = sizes(page)

    /** The screen position of a point on [page] given in points from the page's top-left corner, or null when not laid out. */
    fun screenOf(page: Int, xPt: Float, yPt: Float): Offset? =
        pageOrigin(page)?.let { Offset(it.x + xPt * pixelsPerPoint, it.y + yPt * pixelsPerPoint) }

    /** A distance on the screen, in pixels, as points. */
    fun pointsOf(screenPx: Float): Float = if (pixelsPerPoint > 0f) screenPx / pixelsPerPoint else 0f
}

/** The size of a page in points. */
data class ViewerPageSize(val width: Float, val height: Float)

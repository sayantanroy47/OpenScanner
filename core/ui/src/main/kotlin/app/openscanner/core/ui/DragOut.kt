// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import android.content.ClipData
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.net.Uri
import android.view.View
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Issues the URIs a dragged document carries out of the app (FR-UX-014, drag out).
 *
 * The app implements it. Each URI names one document or page, and carries a token that is valid for a short while, so another app
 * can read exactly the item that was dragged, and nothing else. The file is produced when the other app opens the URI, not when the
 * drag starts, so a drag does not wait for an export.
 */
interface DragOutSource {
    /** A URI for the document's PDF (a scan is exported as a PDF when it is read). Null when no URI can be made. */
    fun documentUri(documentId: String): Uri?

    /** A URI for one page's picture. Null when no URI can be made. */
    fun pageUri(documentId: String, pageId: String): Uri?
}

/** The app's [DragOutSource], provided by the shell. Null (the default) means drag-out is off, so no drag starts. */
val LocalDragOutSource = staticCompositionLocalOf<DragOutSource?> { null }

/** The MIME type a dragged document is offered as. A scan is exported as a PDF, so every document is one. */
const val DRAG_OUT_DOCUMENT_MIME: String = "application/pdf"

/** The MIME type a dragged page is offered as: the page's original picture. */
const val DRAG_OUT_PAGE_MIME: String = "image/jpeg"

/**
 * The grant flags of a drag that another window or app can take. `DRAG_FLAG_GLOBAL` lets the drop land in another window, and
 * `DRAG_FLAG_GLOBAL_URI_READ` lets the receiving app read the URIs after the drag ends (FR-UX-014).
 */
internal const val DRAG_OUT_FLAGS: Int = View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ

/** The clip a drag carries: one URI per item, with the MIME type and label, in the order given. Empty input gives no clip. */
internal fun dragOutClip(uris: List<Uri>, mimeType: String, label: String): ClipData {
    require(uris.isNotEmpty()) { "A drag carries at least one item" }
    val clip = ClipData(label, arrayOf(mimeType), ClipData.Item(uris.first()))
    uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
    return clip
}

/**
 * Starts a drag that carries [uris] out of the app, from [view]. The drag's shadow is a [width] by [height] card in [shadowArgb], so it is
 * the size of the thing dragged. Returns false when there is nothing to carry or the system did not start the drag.
 *
 * Called from a pointer gesture, which is the only place the system allows a drag to start.
 */
fun startDragOut(
    view: View,
    uris: List<Uri>,
    mimeType: String,
    label: String,
    width: Int,
    height: Int,
    shadowArgb: Int,
): Boolean {
    if (uris.isEmpty()) return false
    return view.startDragAndDrop(
        dragOutClip(uris, mimeType, label),
        DragOutShadow(view, width.coerceAtLeast(1), height.coerceAtLeast(1), shadowArgb),
        null,
        DRAG_OUT_FLAGS,
    )
}

/** The picture under the pointer while a dragged item is carried: a flat card, the size of what was dragged. */
private class DragOutShadow(
    view: View,
    private val width: Int,
    private val height: Int,
    private val fill: Int,
) : View.DragShadowBuilder(view) {
    override fun onProvideShadowMetrics(outShadowSize: Point, outShadowTouchPoint: Point) {
        outShadowSize.set(width, height)
        outShadowTouchPoint.set(width / 2, height / 2)
    }

    override fun onDrawShadow(canvas: Canvas) {
        val paint = Paint().apply { color = fill }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }
}

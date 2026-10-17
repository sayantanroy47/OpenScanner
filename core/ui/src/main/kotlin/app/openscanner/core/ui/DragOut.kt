// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import android.content.ClipData
import android.net.Uri
import android.view.View
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropTransferData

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
 * Makes a drag that another window or app can take. The grant flags let the receiving app read the URI after the drag ends, and
 * `DRAG_FLAG_GLOBAL` lets the drop land in another window (FR-UX-014).
 */
internal const val DRAG_OUT_FLAGS: Int = View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ

/** The clip a drag carries: one URI, with its MIME type and label. */
internal fun dragOutClip(uri: Uri, mimeType: String, label: String): ClipData =
    ClipData(label, arrayOf(mimeType), ClipData.Item(uri))

/**
 * Makes this element a source for dragging the document [documentId] out of the app. The URI is asked for when the drag starts (a long
 * press on touch, a drag with a mouse), so a document that has since gone draws no drag.
 *
 * Compose's default detector runs alongside the element's own gestures and does not consume the press, so a combined click or long
 * press still works on the same element.
 */
@Composable
fun Modifier.osDragOutDocument(documentId: String, label: String): Modifier {
    val source = LocalDragOutSource.current
    return dragOut(label = label, mimeType = DRAG_OUT_DOCUMENT_MIME) { source?.documentUri(documentId) }
}

private fun Modifier.dragOut(label: String, mimeType: String, uri: () -> Uri?): Modifier =
    this.dragAndDropSource { _ ->
        uri()?.let { DragAndDropTransferData(clipData = dragOutClip(it, mimeType, label), flags = DRAG_OUT_FLAGS) }
    }

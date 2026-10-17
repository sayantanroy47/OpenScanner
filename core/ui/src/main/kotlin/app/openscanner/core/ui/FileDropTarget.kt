// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.view.DragEvent
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView

/** The kinds of file a drop brings in (FR-UX-014): the same kinds the import picker offers. */
val DroppableFileTypes: List<String> = listOf("application/pdf", "image/*", "image/tiff")

/**
 * Accepts files dragged in from another window or app (FR-UX-014, multi-window).
 *
 * The drop is an Android drag: the source grants read access to the content URIs it sends, and this target asks the activity for that
 * grant when the drop lands. The grant lasts as long as the activity, so the files can be copied after the drop returns (the import copies
 * what it is given before it reads it). A drag that carries no PDF or image is left alone.
 *
 * The listener is set on the Compose host view, which covers the whole window; it is cleared when the composable leaves. Compose's own
 * drag-and-drop targets are not used in this app, so nothing else is listening on that view.
 *
 * @param onDrop receives the dropped content URIs, in the order the source gave them.
 */
@Composable
fun OsFileDropTarget(
    onDrop: (List<Uri>) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    val currentOnDrop by rememberUpdatedState(onDrop)
    DisposableEffect(view) {
        view.setOnDragListener { _, event -> handleDragEvent(view, event) { currentOnDrop(it) } }
        onDispose { view.setOnDragListener(null) }
    }
    Box(modifier) { content() }
}

/**
 * The drag handling, separate from the composable so the decisions are plain: which drags are offered, and which URIs a drop yields.
 * Returns whether the event was handled.
 */
internal fun handleDragEvent(view: View, event: DragEvent, onDrop: (List<Uri>) -> Unit): Boolean = when (event.action) {
    // A drag is offered to this target only when it carries files it accepts.
    DragEvent.ACTION_DRAG_STARTED -> event.clipDescription?.let { description ->
        DroppableFileTypes.any { description.hasMimeType(it) }
    } == true
    DragEvent.ACTION_DRAG_ENTERED,
    DragEvent.ACTION_DRAG_LOCATION,
    DragEvent.ACTION_DRAG_EXITED,
    DragEvent.ACTION_DRAG_ENDED,
    -> true
    DragEvent.ACTION_DROP -> {
        // The grant is requested while the drop is being handled, which is the only time the system gives it out.
        view.context.findActivity()?.requestDragAndDropPermissions(event)
        val uris = urisOf(event)
        if (uris.isNotEmpty()) onDrop(uris)
        uris.isNotEmpty()
    }
    else -> false
}

/** The content URIs a drop carries, in order. Items without a URI (plain text, say) are skipped. */
internal fun urisOf(event: DragEvent): List<Uri> {
    val clip = event.clipData ?: return emptyList()
    return (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
}

/** The activity this context belongs to, looking through any wrappers. Null for a context with no activity. */
internal fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

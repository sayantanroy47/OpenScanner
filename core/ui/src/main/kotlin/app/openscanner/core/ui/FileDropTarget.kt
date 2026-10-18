// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.view.DragEvent
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.platform.LocalContext

/** The kinds of file a drop brings in (FR-UX-014): the same kinds the import picker offers. */
val DroppableFileTypes: List<String> = listOf("application/pdf", "image/*", "image/tiff")

/**
 * Accepts files dragged in from another window or app (FR-UX-014, multi-window).
 *
 * This is Compose's own drop target, so it shares the window's drag manager with every other drop target in the app. (It was once
 * a raw view listener, which replaced that manager for the whole window.) A drag is offered only when it carries a PDF or a picture.
 *
 * The drop is an Android drag: the source grants read access to the content URIs it sends, and the drop asks the activity for that
 * grant while the drop is being handled. The grant lasts as long as the activity, so the files can be copied after the drop returns
 * (the import copies what it is given before it reads it).
 *
 * @param onDrop receives the dropped content URIs, in the order the source gave them. Not called for a drop with no URI in it.
 */
@Composable
fun OsFileDropTarget(
    onDrop: (List<Uri>) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val currentOnDrop by rememberUpdatedState(onDrop)
    val target = remember(context) {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean = receiveDrop(context, event.toAndroidDragEvent()) { uris ->
                currentOnDrop(uris)
            }
        }
    }
    Box(
        modifier.dragAndDropTarget(
            shouldStartDragAndDrop = { event -> acceptsFiles(event.toAndroidDragEvent().clipDescription) },
            target = target,
        ),
    ) {
        content()
    }
}

/** Whether a drag's clip carries a kind of file this target takes. A wildcard type, such as any image, matches the picture types. */
internal fun acceptsFiles(description: ClipDescription?): Boolean =
    description?.let { clip -> DroppableFileTypes.any { clip.hasMimeType(it) } } == true

/** Takes the grant, hands the URIs on, and reports whether the drop was taken. */
internal fun receiveDrop(context: Context, event: DragEvent, onDrop: (List<Uri>) -> Unit): Boolean {
    // The grant is requested while the drop is being handled, which is the only time the system gives it out.
    context.findActivity()?.requestDragAndDropPermissions(event)
    val uris = urisOf(event.clipData)
    if (uris.isNotEmpty()) onDrop(uris)
    return uris.isNotEmpty()
}

/** The content URIs a clip carries, in order. Items without a URI (plain text, say) are skipped. */
internal fun urisOf(clip: ClipData?): List<Uri> {
    if (clip == null) return emptyList()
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

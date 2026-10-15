// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import app.openscanner.core.designsystem.component.LocalOnWhitePaper
import app.openscanner.core.designsystem.theme.OsTheme
import coil3.compose.AsyncImage
import java.io.File

/**
 * A page's thumbnail from the file the pipeline wrote (M1 1.4-15, 1.5-04).
 *
 * One composable for every place a page is shown small - the camera tray, the library card, the document grid - so
 * they all load the same way, crop the same way and look the same while loading. Until there is a file (a page was
 * only just captured, or its thumbnail has not been made yet) it shows the paper colour rather than nothing, so a
 * row of thumbnails does not jump as they arrive.
 *
 * @param path the thumbnail file, or null when there is none yet
 * @param contentDescription what a screen reader says; null for a thumbnail that sits inside a labelled control
 */
@Composable
fun PageThumbnail(
    path: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    /** Where a crop keeps the picture; the library keeps a page's top, where its heading is. */
    alignment: Alignment = Alignment.Center,
    /** What shows until the picture loads, and round a fitted picture; transparent where the page sits on the desk. */
    background: Color = if (LocalOnWhitePaper.current) Color.Transparent else OsTheme.colors.paper,
    /**
     * Keep drawing the last picture that loaded until the new one has: for a picture that changes several times a second
     * (the review's live preview), so it does not blink to the background between frames.
     */
    keepPrevious: Boolean = false,
    /** Called with [path] once its picture has loaded; the review's darkroom reveal waits for it before sweeping. */
    onLoaded: ((String) -> Unit)? = null,
) {
    var loaded by remember { mutableStateOf<String?>(null) }
    Box(modifier.background(background)) {
        val previous = loaded
        if (keepPrevious && previous != null && previous != path) {
            AsyncImage(
                model = remember(previous) { File(previous) },
                contentDescription = null,
                contentScale = contentScale,
                alignment = alignment,
                modifier = Modifier.matchParentSize(),
            )
        }
        if (path != null) {
            val file = remember(path) { File(path) }
            AsyncImage(
                model = file,
                contentDescription = contentDescription,
                contentScale = contentScale,
                alignment = alignment,
                onSuccess = {
                    if (keepPrevious) loaded = path
                    onLoaded?.invoke(path)
                },
                modifier = Modifier.matchParentSize(),
            )
        }
    }
}

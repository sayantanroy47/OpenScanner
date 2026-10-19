// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import app.openscanner.core.common.UprightBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * The bottom of the last piece, faint, across the top of the viewfinder (M1 1.18-02): in the Long mode the next piece is taken
 * with its top repeating that strip, which is what the pieces are joined by. Lining the faint lines up with the real ones below
 * them is the whole instruction.
 */
@Composable
internal fun OverlapGhost(path: String?, modifier: Modifier = Modifier) {
    val picture by produceState<ImageBitmap?>(initialValue = null, path) {
        value = path?.let { withContext(Dispatchers.IO) { UprightBitmap.decodeFile(it, maxEdge = GHOST_EDGE) } }
            ?.asImageBitmap()
    }
    val image = picture ?: return
    Canvas(modifier.fillMaxSize()) {
        val stripRows = (image.height * STRIP).roundToInt().coerceAtLeast(1)
        val height = size.width * stripRows / image.width
        drawImage(
            image = image,
            srcOffset = IntOffset(0, image.height - stripRows),
            srcSize = IntSize(image.width, stripRows),
            dstSize = IntSize(size.width.roundToInt(), height.roundToInt()),
            alpha = GHOST_ALPHA,
        )
    }
}

/** The share of the last piece shown: about the overlap the stitcher wants. */
private const val STRIP = 0.22f
private const val GHOST_ALPHA = 0.42f
private const val GHOST_EDGE = 800

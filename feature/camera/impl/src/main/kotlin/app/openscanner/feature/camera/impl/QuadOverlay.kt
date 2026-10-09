// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import app.openscanner.core.designsystem.motion.DetectionPhase
import app.openscanner.core.designsystem.motion.detectionLight
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.Quad

/**
 * The outline of the page the camera found, drawn over the viewfinder (FR-CAP-002, M1 1.3-03).
 *
 * The detector's quad is a fraction of the viewfinder's picture, and the preview is cropped by the same view
 * port as the analysis frames, so a fraction of the preview view is a fraction of the picture: the mapping is a
 * scale and nothing else. That is the property the shared `ViewPort` exists to give.
 */
@Composable
fun QuadOverlay(
    quad: Quad?,
    modifier: Modifier = Modifier,
    /** The other pages in the picture, outlined beside [quad] when the camera is taking several documents at once. */
    others: List<Quad> = emptyList(),
    /** False while the viewfinder is not running, when there is nothing to search for. */
    searching: Boolean = true,
) {
    val fill = OsTheme.colors.onGlass.copy(alpha = FILL_ALPHA)
    val handle = OsTheme.colors.onGlass
    var size by remember { mutableStateOf(IntSize.Zero) }

    // The screen's one accent is the detection edge (Camera artboard): dashes travel while the detector looks,
    // and the edge goes solid when a page is locked. The fill and the corner handles stay neutral.
    val edge = when {
        quad != null -> quad.toPixels(size.width.toFloat(), size.height.toFloat()).let { it + it.first() }
        searching -> insetFrame(size.width.toFloat(), size.height.toFloat())
        else -> emptyList()
    }
    val phase = when {
        quad != null -> DetectionPhase.LOCKED
        searching && edge.isNotEmpty() -> DetectionPhase.SEARCHING
        else -> DetectionPhase.IDLE
    }
    Box(
        modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .detectionLight(phase, edge),
    ) {
        if (quad != null) {
            Canvas(Modifier.fillMaxSize()) {
                for (page in listOf(quad) + others) {
                    val corners = page.toPixels(this.size.width, this.size.height)
                    val path = Path().apply {
                        moveTo(corners[0].x, corners[0].y)
                        for (i in 1..3) lineTo(corners[i].x, corners[i].y)
                        close()
                    }
                    drawPath(path, fill)
                    corners.forEach { drawCircle(handle, radius = HANDLE_PX, center = it) }
                }
            }
        }
    }
}

/** A rectangle inset from the viewfinder's edges, closed, for the search light to travel round. */
internal fun insetFrame(width: Float, height: Float): List<Offset> {
    if (width <= 0f || height <= 0f) return emptyList()
    val dx = width * SEARCH_INSET
    val dy = height * SEARCH_INSET
    val a = Offset(dx, dy)
    val b = Offset(width - dx, dy)
    val c = Offset(width - dx, height - dy)
    val d = Offset(dx, height - dy)
    return listOf(a, b, c, d, a)
}

/** The four corners in pixels of a `width x height` view. */
internal fun Quad.toPixels(width: Float, height: Float): List<Offset> =
    points.map { Offset(it.x * width, it.y * height) }

private const val FILL_ALPHA = 0.14f
private const val HANDLE_PX = 7f
private const val SEARCH_INSET = 0.1f

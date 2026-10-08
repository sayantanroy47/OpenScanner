// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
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
) {
    if (quad == null) return
    val stroke = OsTheme.colors.onGlass
    val fill = OsTheme.colors.onGlass.copy(alpha = FILL_ALPHA)
    Canvas(modifier.fillMaxSize()) {
        val corners = quad.toPixels(size.width, size.height)
        val path = Path().apply {
            moveTo(corners[0].x, corners[0].y)
            for (i in 1..3) lineTo(corners[i].x, corners[i].y)
            close()
        }
        drawPath(path, fill)
        drawPath(path, stroke, style = Stroke(width = STROKE_PX))
        corners.forEach { drawCircle(stroke, radius = HANDLE_PX, center = it) }
    }
}

/** The four corners in pixels of a `width x height` view. */
internal fun Quad.toPixels(width: Float, height: Float): List<Offset> =
    points.map { Offset(it.x * width, it.y * height) }

private const val FILL_ALPHA = 0.14f
private const val STROKE_PX = 4f
private const val HANDLE_PX = 7f

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.layout

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Softens the top edge of a list that scrolls under a header that stays (round 4): while [scrolled] says rows have gone up past the
 * edge, the list's first [height] fades out, so a row dissolves under the header instead of being cut in a straight line through its
 * words. At rest nothing is drawn differently.
 *
 * [scrolled] is read while drawing, so a scroll redraws the edge and recomposes nothing.
 */
fun Modifier.scrolledTopFade(height: Dp = 20.dp, scrolled: () -> Boolean): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            if (scrolled()) {
                drawRect(
                    brush = Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black, startY = 0f, endY = height.toPx()),
                    blendMode = BlendMode.DstIn,
                )
            }
        }

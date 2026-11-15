// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * The paper fade under the dock (the redesign's Library plan, item 5): a vertical gradient from clear to the
 * screen's paper at 92 %, so the Scan orb and the dock never sit on a document row. Rows scroll *into* the fade and
 * soften before they reach the glass.
 *
 * Just the part: the shell places it at the bottom of the content, under the dock and over the list, in the same
 * box (R.4). It takes no touches (it has no click handler, so taps pass to the rows under it).
 *
 * "Paper" here is the colour the screen's paper surface paints, the `background` token, so the fade meets the paper
 * exactly rather than ending in a band of a slightly different tone.
 *
 * @param height the fade's height; the board's 120 dp covers the dock and the orb's cut-out on a phone.
 * @param base the part of [height] at the bottom that is not fade but what the dock stands on (the navigation bar). It is painted
 * at the fade's full strength, and the fade itself keeps its own height above it. Stretched over both, as it was, the fade was at a
 * little over half its strength behind the bar on a phone with three navigation keys, and rows showed through the dock (owner's
 * screenshot, round 4).
 */
@Composable
fun DockFade(modifier: Modifier = Modifier, height: Dp = DockFadeHeight, base: Dp = 0.dp) {
    val paper = OsTheme.colors.background
    val fade = dockFadeShare(height.value, base.value)
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .background(
                Brush.verticalGradient(
                    0f to paper.copy(alpha = 0f),
                    FADE_KNEE * fade to paper.copy(alpha = DOCK_FADE_ALPHA * 0.75f),
                    fade to paper.copy(alpha = DOCK_FADE_ALPHA),
                    1f to paper.copy(alpha = DOCK_FADE_ALPHA),
                ),
            ),
    )
}

/** The share of a fade [height] tall that fades, the rest ([base]) being painted at full strength. Pure, so it is tested. */
internal fun dockFadeShare(height: Float, base: Float): Float =
    if (height <= 0f) 1f else ((height - base.coerceAtLeast(0f)) / height).coerceIn(0.01f, 1f)

/** The board's fade height under the dock. */
val DockFadeHeight: Dp = 120.dp

/** The fade ends at paper 92 %: a row is still faintly there, so the list does not look cut off. */
private const val DOCK_FADE_ALPHA = 0.92f

/** Most of the fade happens in the first half, so the dock's own band is nearly solid. */
private const val FADE_KNEE = 0.5f

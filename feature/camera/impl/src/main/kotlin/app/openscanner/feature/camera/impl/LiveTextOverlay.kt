// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.feature.camera.contract.LiveTextLine

/**
 * The lines Text grab reads in the viewfinder, outlined where they are on the preview, each one a target to tap (M1 1.15-01).
 *
 * A line's box is a fraction of the analysis frame, and the preview is cropped by the same view port, so a fraction of this
 * box is the same place on the picture ([QuadOverlay] relies on the same). Only the outlines take touches: the rest of the
 * viewfinder is left to the camera.
 */
@Composable
internal fun LiveTextOverlay(lines: List<LiveTextLine>, onPick: (LiveTextLine) -> Unit, modifier: Modifier = Modifier) {
    val outline = OsTheme.colors.accentFill
    BoxWithConstraints(modifier.fillMaxSize()) {
        for (line in lines) {
            val width = maxWidth * (line.right - line.left) + PAD * 2
            val height = maxHeight * (line.bottom - line.top) + PAD * 2
            // The touch target is at least 48 dp square, centred on the line, so a short line of small print is still easy to hit;
            // the outline itself stays the line's own size.
            val hitWidth = maxOf(width, MIN_TOUCH)
            val hitHeight = maxOf(height, MIN_TOUCH)
            val centreX = maxWidth * ((line.left + line.right) / 2f)
            val centreY = maxHeight * ((line.top + line.bottom) / 2f)
            Box(
                Modifier
                    .offset(centreX - hitWidth / 2f, centreY - hitHeight / 2f)
                    .size(hitWidth, hitHeight)
                    .semantics { role = Role.Button }
                    .clickable { onPick(line) },
                contentAlignment = Alignment.Center,
            ) {
                // The line's text is on the drawn outline: the button merges its children, and Compose gives a merging node with
                // children no description of its own, so TalkBack would hear only "Button" (found by the accessibility checks).
                Box(
                    Modifier
                        .size(width, height)
                        .semantics { contentDescription = line.text }
                        .border(1.5.dp, outline, RoundedCornerShape(6.dp)),
                )
            }
        }
    }
}

private val PAD = 3.dp
private val MIN_TOUCH = 48.dp

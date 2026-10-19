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
    val outline = OsTheme.colors.accent
    BoxWithConstraints(modifier.fillMaxSize()) {
        for (line in lines) {
            val left = maxWidth * line.left - PAD
            val top = maxHeight * line.top - PAD
            val width = maxWidth * (line.right - line.left) + PAD * 2
            val height = maxHeight * (line.bottom - line.top) + PAD * 2
            Box(
                Modifier
                    .offset(left, top)
                    .size(width, height)
                    .border(1.5.dp, outline, RoundedCornerShape(6.dp))
                    .semantics {
                        role = Role.Button
                        contentDescription = line.text
                    }
                    .clickable { onPick(line) },
            )
        }
    }
}

private val PAD = 3.dp

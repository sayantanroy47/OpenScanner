// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.glass.rememberGlassState
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * The camera's chrome material (`.cam` on the board): the camera is always dark, whatever the app's theme, so these
 * are fixed values rather than theme roles.
 */
object CameraChrome {
    /** The board's warm white, for text and icons over the viewfinder. */
    val ink = Color(0xFFF5F0E8)

    /** Text on a light chip over the viewfinder (the tray's count badge, a chosen control). */
    val onInk = Color(0xFF1A1714)

    /** The chrome's fill: dark and mostly opaque, so a control reads over any picture. */
    val fill = Color(0xBD1C1916)

    /** [fill] without its transparency, for a sheet that must hide what is under it (the book's start-page sheet). */
    val sheet = Color(0xFF1C1916)

    /** The chrome's faint rim. */
    val rim = Color.White.copy(alpha = 0.1f)
}

/**
 * A control drawn in the camera's chrome: the dark fill, the faint rim and a soft shadow. Over a live picture a blur costs
 * the most and reads the worst, so the camera never uses the glass blur.
 */
fun Modifier.cameraChrome(shape: Shape): Modifier = this
    .shadow(elevation = 12.dp, shape = shape, ambientColor = Color.Black, spotColor = Color.Black)
    .clip(shape)
    .background(CameraChrome.fill)
    .border(1.dp, CameraChrome.rim, shape)

/**
 * The one-time note after the first saved page (Milestone R, R.12): a glass note that says where the page is, with Keep it
 * and Scan another page. The words are the caller's, because the note is shown by the screen that saves the page, and each
 * module names its own strings.
 *
 * The message is a live region, so a screen reader says it once when the note appears.
 */
@Composable
fun FirstSaveNote(
    message: String,
    keepLabel: String,
    scanAnotherLabel: String,
    onKeep: () -> Unit,
    onScanAnother: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val glass = rememberGlassState()
    GlassSurface(
        state = glass,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(OsTheme.shape.card),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = message,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Spacer(Modifier.height(12.dp))
            OsPrimaryButton(text = keepLabel, onClick = onKeep, modifier = Modifier.fillMaxWidth())
            OsTextButton(text = scanAnotherLabel, onClick = onScanAnother)
        }
    }
}

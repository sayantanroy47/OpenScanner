// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.camera.impl

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * The camera's own icons.
 *
 * `material-icons-core` has no torch, and the extended set is a 40 MB dependency for one glyph. A vector drawn here
 * costs a few lines and keeps the icon set the design's rather than a library's (M1 1.2).
 */
internal object CameraIcons {
    /** A lightning bolt: the torch. */
    val Bolt: ImageVector by lazy {
        ImageVector.Builder(
            name = "Bolt",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply {
            path(fill = SolidColor(Color.Black)) {
                moveTo(13.5f, 2f)
                lineTo(5f, 13.5f)
                horizontalLineTo(10.5f)
                lineTo(9.5f, 22f)
                lineTo(19f, 10f)
                horizontalLineTo(13.5f)
                close()
            }
        }.build()
    }
}

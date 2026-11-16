// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.ui.graphics.Color
import app.openscanner.core.model.DocumentColor

/**
 * The colour a document's colour label is drawn in (critique 2026-10-26: the labels were names only, "Saffron, Clay, Sage", with
 * nothing to recognise them by). Mid-tones that read on the light and the dark paper alike, picked from the Quiet glass palette's
 * warm family so a label never shouts louder than the one saffron accent.
 */
fun documentColorSwatch(color: DocumentColor): Color = when (color) {
    // Darker than the first pick so the dot reaches 3:1 on white (WCAG 1.4.11, A13c-031): 2.3:1 before, 3.6:1 now.
    DocumentColor.SAFFRON -> Color(0xFFB87A1E)

    DocumentColor.CLAY -> Color(0xFFC06A4C)

    DocumentColor.SAGE -> Color(0xFF7F9B6F)

    DocumentColor.SLATE -> Color(0xFF5F7589)

    DocumentColor.PLUM -> Color(0xFF8C5B87)
}

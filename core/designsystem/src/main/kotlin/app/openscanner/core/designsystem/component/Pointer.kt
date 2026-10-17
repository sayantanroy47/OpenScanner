// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import app.openscanner.core.designsystem.theme.OsTheme

/*
 * Mouse and trackpad (FR-UX-008: ChromeOS, DeX). A touch screen never hovers, so these rules are invisible on a phone
  * and only change what a pointer sees: the hand over anything clickable, and a faint tint on the card or button under
  * it.
 */

/** The hover tint for a card or button: the ink colour at a low alpha, so it reads on paper and on glass alike. */
private const val HOVER_TINT_ALPHA = 0.06f

/**
 * Makes a clickable area react to a pointer: the cursor becomes a hand, and [interaction] reports the hover so the
 * caller can draw [osHoverTint]. Pass the same source the clickable uses, so a press and a hover share one state.
 */
fun Modifier.osPointer(interaction: MutableInteractionSource, enabled: Boolean = true): Modifier = this
    .hoverable(interactionSource = interaction, enabled = enabled)
    .pointerHoverIcon(PointerIcon.Hand)

/** The hover tint behind a hovered card or button. Nothing is drawn while [hovered] is false. */
@Composable
fun Modifier.osHoverTint(hovered: Boolean): Modifier =
    background(OsTheme.colors.ink.copy(alpha = if (hovered) HOVER_TINT_ALPHA else 0f))

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.unit.dp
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

/**
 * The pressed state of a control that has no other: a faint ink wash while a finger holds it. Most of these controls draw no ripple
 * (their indication is null), and the primary button's press scale is motion, so under reduce motion a press showed nothing at all.
 * A colour change is not motion, so this stays under reduce motion.
 */
@Composable
fun Modifier.osPressTint(interaction: InteractionSource): Modifier {
    val pressed by interaction.collectIsPressedAsState()
    return background(OsTheme.colors.ink.copy(alpha = pressWashAlpha(pressed)))
}

/** The strength of the pressed wash: [PRESS_TINT_ALPHA] while pressed, none at rest. Pure, so the rule is tested without a composition. */
internal fun pressWashAlpha(pressed: Boolean): Float = if (pressed) PRESS_TINT_ALPHA else 0f

private const val PRESS_TINT_ALPHA = 0.12f

/** The width of the keyboard focus ring: 2 dp, drawn on the control's own edge. */
private val FOCUS_RING_WIDTH = 2.dp

/**
 * The keyboard and D-pad focus ring (WCAG 2.4.7 Focus Visible; Material 3 draws a focus state for every focusable
 * control). Without it a control that has the focus looks exactly like one that does not, so a person on a hardware
 * keyboard or a D-pad cannot see where they are.
 *
 * [interaction] must be the source the control's clickable uses, so the focus state comes from the same place as the press.
 * The ring is drawn in the theme's ink over the control's [shape], only while the control holds focus; a touch tap does
 * not draw it. It is not a glow, and it is not on controls that do not have the focus, so the look of the resting screen is unchanged.
 */
@Composable
fun Modifier.osFocusRing(interaction: InteractionSource, shape: Shape): Modifier {
    val focused by interaction.collectIsFocusedAsState()
    val ring = OsTheme.colors.ink
    // Read in the draw, so moving the focus redraws the ring and recomposes nothing.
    return drawWithContent {
        drawContent()
        if (focused) {
            drawOutline(
                outline = shape.createOutline(size, layoutDirection, this),
                color = ring,
                style = Stroke(width = FOCUS_RING_WIDTH.toPx()),
            )
        }
    }
}

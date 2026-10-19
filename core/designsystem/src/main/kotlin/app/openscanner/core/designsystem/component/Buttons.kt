// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.icon.OsIcon
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme

/**
 * How much of the accent a button spends (M1 task 1.2-06).
 *
 * The board's rule is *"Saffron used only on the orb"* on the library screen, and it is a rule about the
 * **screen** rather than about the button: the orb is the one Saffron thing a browsing user sees, and a second
 * one splits the attention the orb is there to take. So a screen that already draws the orb asks for [INK],
 * and a screen with no orb (a dialog, a sheet, the review editor) can ask for [ACCENT].
 *
 * It is a parameter rather than a separate component because the two differ in exactly one colour, and a
 * second button would drift in radius, height and press behaviour within a release.
 *
 * ## The vocabulary this file belongs to
 *
 * The design system's interactive components. Every one reads semantic tokens only — no colour literals, no raw
 * fonts — carries a role and a label for TalkBack, and uses a spring from `MotionTokens` so a theme can retune
 * the felt behaviour of the whole app at once (FR-UX-001, FR-UX-002, FR-UX-009). Icons are [ImageVector]s
 * because that is what the app's icon set is.
 */
enum class ButtonTone {
    /** Filled with the accent. For a screen with no orb of its own. */
    ACCENT,

    /** Filled with ink on paper. For a screen where the orb is the accent. */
    INK,
}

/**
 * The primary action on a screen.
 *
 * The press scale reads `OsTheme.motion`, so **under reduce motion the button does not scale** — which matters
 * more than it sounds: a button that springs while everything else is still is the most noticeable motion on a
 * screen, and it was hard-coded to a constant before this.
 */
@Composable
fun OsPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    tone: ButtonTone = ButtonTone.ACCENT,
) {
    val motion = OsTheme.motion
    val interaction = remember { MutableInteractionSource() }
    var taps by remember { mutableIntStateOf(0) }
    val pressed by interaction.collectIsPressedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val scale = if (!motion.animationsEnabled) {
        1f
    } else {
        val animated by animateFloatAsState(
            targetValue = if (pressed) 0.97f else 1f,
            animationSpec = motion.press,
            label = "primaryButtonPress",
        )
        animated
    }
    val background = when {
        !enabled -> OsTheme.colors.accentSoft
        tone == ButtonTone.ACCENT -> OsTheme.colors.accent
        else -> OsTheme.colors.ink
    }
    val contentColor = when {
        !enabled -> OsTheme.colors.inkMuted
        tone == ButtonTone.ACCENT -> OsTheme.colors.onAccent
        else -> OsTheme.colors.paper
    }
    Row(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .defaultMinSize(minHeight = 52.dp)
            // The board's primary action is a pill (Save, Share, Next), not a rounded rectangle.
            .clip(RoundedCornerShape(percent = 50))
            .background(background)
            .osHoverTint(hovered)
            .osPointer(interaction, enabled)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    taps++
                    onClick()
                },
            )
            .padding(horizontal = 22.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            OsIcon(icon, contentDescription = null, tint = contentColor, play = taps, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text = text, color = contentColor, style = MaterialTheme.typography.labelLarge)
    }
}

/** A quieter button for secondary actions in a sheet or a toolbar. */
@Composable
fun OsSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    var taps by remember { mutableIntStateOf(0) }
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 50.dp)
            // The board's secondary action (Save to device, Print) is a soft field fill with no outline.
            .clip(RoundedCornerShape(18.dp))
            .background(OsTheme.colors.field)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    taps++
                    onClick()
                },
            )
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            OsIcon(
                icon,
                contentDescription = null,
                tint = OsTheme.colors.ink,
                play = taps,
                modifier = Modifier.size(19.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(text = text, color = OsTheme.colors.ink, style = MaterialTheme.typography.titleSmall)
    }
}

/** A text-only button for the least prominent action. */
@Composable
fun OsTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    Text(
        text = text,
        // Ink, not saffron: the board spends its one accent on the primary action, and quiet actions
        // (Reset, Edit, Copy all) are secondary ink.
        color = color ?: OsTheme.colors.inkMuted,
        style = MaterialTheme.typography.titleSmall,
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(OsTheme.shape.chip))
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 14.dp),
    )
}

/**
 * A round icon button. Used by the camera controls, the dock slots and the crop toolbar, where the
 * 48 dp target is also the visual size (FR-UX-009).
 */
@Composable
fun OsIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
    size: Dp = 48.dp,
    tint: Color? = null,
    /** Lights the icon's saffron detail (the Fold family's active state), e.g. the torch while it is on. */
    active: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val effective = tint ?: OsTheme.colors.ink
    // Each tap plays the icon's own moment (idea board 02).
    var taps by remember { mutableIntStateOf(0) }
    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(percent = 50))
            .background(if (selected) OsTheme.colors.field else Color.Transparent)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    taps++
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        OsIcon(
            icon = icon,
            contentDescription = contentDescription,
            tint = if (enabled) effective else OsTheme.colors.inkFaint,
            active = active && enabled,
            play = taps,
            modifier = Modifier.size(size * 0.48f),
        )
    }
}

/**
 * A pill chip; `selected` fills it.
 *
 * ## Why selection has a tone (M1 task 1.2-07)
 *
 * The design board fills a **selected filter chip with ink on paper**, not with Saffron — the same rule the
 * library screen follows for its empty-state button, and for the same reason: Saffron marks the one action a
 * screen is *for*, and on Search that is nothing in particular while the user is choosing a filter. A chip row
 * is a set of peers, and filling one peer with the accent makes it look like the screen's primary action.
 *
 * [ChipTone.ACCENT] remains the default because it is what the gallery and the older call sites expect;
 * [ChipTone.INK] is what a *filter* row wants.
 */
enum class ChipTone {
    /** Selected fill is the accent's soft tint with an accent border. */
    ACCENT,

    /** Selected fill is ink with paper text — the board's filter row. */
    INK,
}

/** A pill chip; `selected` fills it according to [tone], and `leading` adds an icon. */
@Composable
fun OsChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    enabled: Boolean = true,
    leading: ImageVector? = null,
    tone: ChipTone = ChipTone.ACCENT,
) {
    val interaction = remember { MutableInteractionSource() }
    var taps by remember { mutableIntStateOf(0) }
    // The board has one chip: a soft field fill, and an ink fill with paper text when chosen. [tone] is kept for
    // callers but no longer changes the look — saffron selection spent the screen's one accent on a filter.
    val background = if (selected) OsTheme.colors.ink else OsTheme.colors.field
    // **The two tones differ in the unselected case as well, and that is not an oversight.** An unselected
    // accent chip's label has always been `inkMuted` — a de-emphasised peer beside an accent-filled one. The ink
    // tone uses `ink` for unselected, because on a filter row where *selection is the ink fill*, a label that
    // also brightened when chosen would report the same change twice.
    //
    // The first version of this refactor collapsed both to `inkMuted`, and the camera's `Grid` and `Close`
    // baselines failed. That is what a baseline is for, and worth recording: it caught a two-token difference
    // nobody would have seen in review.
    val contentColor = when {
        !enabled -> OsTheme.colors.inkFaint
        selected -> OsTheme.colors.paper
        else -> OsTheme.colors.inkMuted
    }
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 36.dp)
            .clip(RoundedCornerShape(percent = 50))
            .background(background)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    taps++
                    onClick()
                },
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            OsIcon(
                leading,
                contentDescription = null,
                tint = contentColor,
                play = taps,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = text,
            color = contentColor,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

/** A section header with the app's small-caps treatment. */
@Composable
fun OsSectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = AppType.sectionHeader,
        color = OsTheme.colors.inkFaint,
        modifier = modifier.padding(start = 22.dp, end = 22.dp, top = 24.dp, bottom = 12.dp),
    )
}

/** A labelled row used by Settings and the details sheet. */
@Composable
fun OsListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 58.dp)
            .then(
                if (onClick != null) {
                    Modifier
                        .osHoverTint(hovered)
                        .osPointer(interaction)
                        .clickable(
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Button,
                            onClick = onClick,
                        )
                } else {
                    Modifier
                },
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            Icon(leading, contentDescription = null, tint = OsTheme.colors.inkMuted, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(16.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = OsTheme.colors.ink, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) {
                Text(
                    subtitle,
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            CompositionLocalProvider(LocalContentColor provides OsTheme.colors.inkMuted) { trailing() }
        }
    }
}

/** A vertical gap at 4 dp steps; the app's spacing rhythm. */
@Composable
fun OsGap(steps: Int = 2) {
    Spacer(Modifier.size((steps * 4).dp))
}

/** Converts an [ImageVector] to a painter, for a call site that needs one. */
@Composable
fun vectorPainter(icon: ImageVector) = rememberVectorPainter(icon)

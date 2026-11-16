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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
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
        tone == ButtonTone.ACCENT -> OsTheme.colors.accentFill
        else -> OsTheme.colors.ink
    }
    val contentColor = when {
        !enabled -> OsTheme.colors.inkMuted
        tone == ButtonTone.ACCENT -> OsTheme.colors.onAccentFill
        else -> OsTheme.colors.paper
    }
    // The accent button is a sibling of the Scan orb: the same saffron, lit from above, with a soft shadow of its own colour.
    // A flat fill of the light themes' dark amber read as a brown slab beside the orb (owner, 1.0.0).
    val lit = enabled && tone == ButtonTone.ACCENT
    val pill = RoundedCornerShape(percent = 50)
    Row(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .defaultMinSize(minHeight = 52.dp)
            .then(
                if (lit) {
                    Modifier.shadow(elevation = 6.dp, shape = pill, clip = false, ambientColor = background, spotColor = background)
                } else {
                    Modifier
                },
            )
            // The board's primary action is a pill (Save, Share, Next), not a rounded rectangle.
            .clip(pill)
            .then(
                if (lit) {
                    Modifier
                        .background(Brush.verticalGradient(listOf(lerp(background, Color.White, PRIMARY_LIFT), background)))
                        .drawBehind {
                            // The light along the top edge, as on the glass surfaces.
                            val inset = size.height / 2f
                            drawLine(
                                color = Color.White.copy(alpha = PRIMARY_RIM_ALPHA),
                                start = Offset(inset, 1.dp.toPx()),
                                end = Offset(size.width - inset, 1.dp.toPx()),
                                strokeWidth = 1.dp.toPx(),
                            )
                        }
                } else {
                    Modifier.background(background)
                },
            )
            .osHoverTint(hovered)
            .osPressTint(interaction)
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
            .padding(horizontal = 22.dp, vertical = 14.dp)
            .osFocusRing(interaction, RoundedCornerShape(percent = 50)),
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
            .osPressTint(interaction)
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
            .padding(horizontal = 20.dp, vertical = 12.dp)
            .osFocusRing(interaction, RoundedCornerShape(18.dp)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        // A disabled secondary button must look disabled, not just refuse the tap: its ink fades to the faint ink.
        val content = if (enabled) OsTheme.colors.ink else OsTheme.colors.inkFaint
        if (icon != null) {
            OsIcon(
                icon,
                contentDescription = null,
                tint = content,
                play = taps,
                modifier = Modifier.size(19.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(text = text, color = content, style = MaterialTheme.typography.titleSmall)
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
        // (Reset, Edit, Copy all) are secondary ink. Disabled, it fades to the faint ink whatever colour it was asked for.
        color = when {
            !enabled -> OsTheme.colors.inkFaint
            else -> color ?: OsTheme.colors.inkMuted
        },
        style = MaterialTheme.typography.titleSmall,
        modifier = modifier
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(OsTheme.shape.chip))
            .osPressTint(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .osFocusRing(interaction, RoundedCornerShape(OsTheme.shape.chip)),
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
            .osPressTint(interaction)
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
            .osFocusRing(interaction, RoundedCornerShape(percent = 50)),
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
 * A pill chip's selection tone. Kept for source compatibility: since R.1 both tones draw the same quiet selection.
 *
 * ## Why selection has no colour of its own (M1 task 1.2-07, then R.1)
 *
 * Saffron marks the one action a screen is *for*, and a chip row is a set of peers: filling one peer with the accent
 * makes it look like the screen's primary action. M1 moved selection to an ink fill with paper text; the 2026-10
 * critique then found that ink fill read as a **black slab** ("Selected sort chips render as heavy black slabs"), the
 * loudest thing on the Library. R.1 (the redesign's quiet chips) draws a selected chip as **raised paper with an
 * `inkFaint` rim**: the chosen peer lifts a little, and nothing on the row shouts.
 */
enum class ChipTone {
    /** Historically the accent's soft tint. Draws the quiet selection. */
    ACCENT,

    /** Historically ink with paper text. Draws the quiet selection. */
    INK,
}

/**
 * A pill chip for **filters** (the redesign's rule: `OsChip` keeps filters only; two or three answers are an
 * [OsSegmentedControl], more are a row that opens a sheet).
 *
 * - Unselected: a soft field fill and muted ink.
 * - Selected: raised paper (the segmented control's chosen pill), a hairline `inkFaint` rim and full ink. Never a
 *   black slab, never saffron.
 * - The **touch target is 48 dp high** (FR-UX-009); the pill itself is drawn at 40 dp inside it, so a row of chips
 *   keeps the board's rhythm while every chip is a full-size target.
 *
 * TalkBack hears the label, the button role and "selected" when it is.
 *
 * @param tone kept for source compatibility; it no longer changes the look (see [ChipTone]).
 */
@Composable
fun OsChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    enabled: Boolean = true,
    leading: ImageVector? = null,
    @Suppress("UNUSED_PARAMETER") tone: ChipTone = ChipTone.ACCENT,
    /** A colour dot before the label, for a choice that is a colour (a document's colour label). */
    swatch: Color? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    var taps by remember { mutableIntStateOf(0) }
    val colors = OsTheme.colors
    val pill = RoundedCornerShape(percent = 50)
    val contentColor = when {
        !enabled -> colors.inkFaint
        selected -> colors.ink
        else -> colors.inkMuted
    }
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = CHIP_TOUCH_HEIGHT)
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
            .semantics { this.selected = selected }
            .osFocusRing(interaction, pill),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .defaultMinSize(minHeight = CHIP_PILL_HEIGHT)
                .then(
                    if (selected) {
                        // Raised paper: the same lift the segmented control gives its chosen pill.
                        Modifier
                            .shadow(1.dp, pill)
                            .clip(pill)
                            .background(colors.paper)
                            .border(1.dp, colors.inkFaint, pill)
                    } else {
                        Modifier
                            .clip(pill)
                            .background(colors.field)
                    },
                )
                .osPressTint(interaction)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (swatch != null) {
                Box(
                    Modifier
                        .size(12.dp)
                        .clip(RoundedCornerShape(percent = 50))
                        .background(swatch)
                        .border(1.dp, colors.ink.copy(alpha = 0.18f), RoundedCornerShape(percent = 50)),
                )
                Spacer(Modifier.width(8.dp))
            }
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
}

/** A chip's touch target: the app-wide 48 dp floor (FR-UX-009). */
private val CHIP_TOUCH_HEIGHT = 48.dp

/** The pill drawn inside the target: the board's 40 dp control height. */
private val CHIP_PILL_HEIGHT = 40.dp

/**
 * The danger action of a confirm (the board's `.btn.danger`): a soft error wash with error ink, full width when the
 * caller asks for it. It is never the default answer: in a [ConfirmSheet] the safe button below it is.
 */
@Composable
fun OsDangerButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    var taps by remember { mutableIntStateOf(0) }
    val colors = OsTheme.colors
    val content = if (enabled) colors.error else colors.inkFaint
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 52.dp)
            .clip(RoundedCornerShape(percent = 50))
            // Disabled, the wash fades to the field fill, so a danger button that cannot be pressed does not look live.
            .background(if (enabled) colors.error.copy(alpha = DANGER_WASH_ALPHA) else colors.field)
            .osPressTint(interaction)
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
            .padding(horizontal = 22.dp, vertical = 14.dp)
            .osFocusRing(interaction, RoundedCornerShape(percent = 50)),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            OsIcon(icon, contentDescription = null, tint = content, play = taps, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text = text, color = content, style = MaterialTheme.typography.labelLarge)
    }
}

/** The board's `--dangersoft`: the error colour at 14 % (dark) to 10 % (light); one value reads on both. */
private const val DANGER_WASH_ALPHA = 0.13f

/** A section header with the app's small-caps treatment. */
@Composable
fun OsSectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = AppType.sectionHeader,
        color = OsTheme.colors.inkFaint,
        // A heading for TalkBack, so its headings can be reached by the heading gesture.
        modifier = modifier.padding(start = 22.dp, end = 22.dp, top = 24.dp, bottom = 12.dp).semantics { heading() },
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
    // Inside a settings card the frame supplies the inset (A13b-040).
    val inset = if (LocalInSettingsFrame.current) 0.dp else 16.dp
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 58.dp)
            .then(
                if (onClick != null) {
                    Modifier
                        .osHoverTint(hovered)
                        .osPressTint(interaction)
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
            .then(if (onClick != null) Modifier.osFocusRing(interaction, RoundedCornerShape(OsTheme.shape.row)) else Modifier)
            .padding(horizontal = inset, vertical = 10.dp),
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

/** How far the top of the accent button's fill is lifted toward white. */
private const val PRIMARY_LIFT = 0.36f

/** The strength of the light along the accent button's top edge. */
private const val PRIMARY_RIM_ALPHA = 0.55f

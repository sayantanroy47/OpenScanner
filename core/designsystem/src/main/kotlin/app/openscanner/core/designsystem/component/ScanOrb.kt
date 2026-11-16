// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.openscanner.core.designsystem.glass.LocalTiltLight
import app.openscanner.core.designsystem.glass.TILT_LIGHT_REST
import app.openscanner.core.designsystem.icon.OsIcon
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import kotlin.math.roundToInt

/**
 * The Scan orb (PRD §12).
 *
 * Saffron glass with a shape morph. It is the v1.0 entry point to the camera, so it is the one
 * control that is always present. The morph animates the *shape*, never the blur radius (ARD §6).
 */
@Composable
fun ScanOrb(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 76.dp,
    contentDescription: String,
    label: String? = null,
    busy: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    // Under reduce motion the press and the busy morph land on their end state at once (a snap), as the motion contract asks:
    // a fast spring is still a movement.
    val animate = OsTheme.motion.animationsEnabled
    val morph by animateFloatAsState(
        targetValue = if (pressed) {
            0.82f
        } else if (busy) {
            0.55f
        } else {
            0f
        },
        animationSpec = if (animate) OsTheme.motion.expressive else snap(),
        label = "orbMorph",
    )
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = if (animate) OsTheme.motion.press else snap(),
        label = "orbScale",
    )
    val look = OrbLook.of(OsTheme.spec.dark)
    val shape = RoundedCornerShape(percent = 50)
    val tilt = LocalTiltLight.current

    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            // The board's warm glow under the orb (`0 10px 26px var(--orbglow)`).
            .shadow(elevation = 14.dp, shape = shape, ambientColor = look.glow, spotColor = look.glow)
            .clip(shape)
            .orbFill(look = look, morph = morph, tilt = tilt)
            .border(width = 1.dp, color = look.rim, shape = shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription }
            .osFocusRing(interaction, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (label != null) {
            Text(text = label, color = look.ink, style = MaterialTheme.typography.labelLarge)
        } else {
            Icon(
                imageVector = OsIcons.Scan,
                contentDescription = null,
                tint = look.ink,
                modifier = Modifier.size(size * 0.4f),
            )
        }
    }
}

/**
 * The camera's shutter is the Scan orb itself, ringed in white (idea board 18): the orb the person tapped on the
 * library travels down into the viewfinder and becomes the button that takes the picture.
 *
 * [modifier] goes on the orb, so a shared-element modifier makes the orb (not the ring) the thing that travels.
 */
@Composable
fun OrbShutter(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = 66.dp,
    busy: Boolean = false,
    ringColor: Color = Color.White.copy(alpha = 0.92f),
) {
    Box(
        Modifier
            .size(size + 16.dp)
            .border(3.dp, ringColor, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        ScanOrb(
            onClick = onClick,
            contentDescription = contentDescription,
            size = size,
            busy = busy,
            modifier = modifier,
        )
    }
}

/**
 * The saffron glass of the orb, from the board's `--orb`, `--orbrim`, `--orbink` and `--orbglow`: a radial
 * gradient lit from the top-left (cream to saffron to bronze), a bright rim, dark ink and a warm glow.
 */
private data class OrbLook(
    val stops: List<Color>,
    val rim: Color,
    val ink: Color,
    val glow: Color,
) {
    companion object {
        private val dark = OrbLook(
            stops = listOf(Color(0xEBFFEAB3), Color(0xA8F2B13A), Color(0x99B06C12)),
            rim = Color(0xA6FFECBE),
            ink = Color(0xFF2A1A00),
            glow = Color(0x4DF2B13A),
        )
        private val light = OrbLook(
            stops = listOf(Color(0xFAFFF3D6), Color(0xD1FACC78), Color(0xB8D69228)),
            rim = Color(0xE6FFFFFF),
            ink = Color(0xFF3A2400),
            glow = Color(0x47D69228),
        )

        fun of(dark: Boolean): OrbLook = if (dark) this.dark else light
    }
}

private fun Modifier.orbFill(look: OrbLook, morph: Float, tilt: State<Float>): Modifier = drawWithCache {
    // `radial-gradient(120% 120% at 30% 18%, …)`: the light source sits up and to the left; a press moves it in.
    val center = Offset(
        x = this.size.width * (0.30f + 0.10f * morph),
        y = this.size.height * (0.18f + 0.06f * morph),
    )
    val brush = Brush.radialGradient(
        colorStops = arrayOf(0f to look.stops[0], 0.44f to look.stops[1], 1f to look.stops[2]),
        center = center,
        radius = this.size.minDimension * 1.2f,
    )
    onDrawBehind {
        drawRect(brush)
        // The specular highlight: a soft white ellipse near the top-left, tilted -20 degrees. It slides with the tilt
        // light (idea board 07), read here so a tilt redraws the orb without recomposing it.
        val shift = (tilt.value - TILT_LIGHT_REST) * ORB_TILT_TRAVEL * this.size.width
        val spot = Offset(this.size.width * 0.38f + shift, this.size.height * 0.21f)
        val highlight = Brush.radialGradient(
            colors = listOf(Color.White.copy(alpha = 0.75f), Color.White.copy(alpha = 0f)),
            center = spot,
            radius = this.size.minDimension * 0.24f,
        )
        rotate(-20f, pivot = spot) {
            drawOval(
                brush = highlight,
                topLeft = Offset(spot.x - this.size.width * 0.21f, this.size.height * 0.12f),
                size = Size(this.size.width * 0.42f, this.size.height * 0.2f),
            )
        }
    }
}

/**
 * One stop of the dock: a line icon, its label and a dot under the active one — the board's dock item, in ink rather than
 * saffron (the orb is the dock's one accent).
 *
 * The slot takes the width its caller gives it, so the four stops share a bar of any width (Milestone R, N2). [labelAlpha]
 * fades the label as the dock slims on scroll. With [showLabel] false the label is not drawn at all (small widths and large
 * text); the slot's content description carries the name for TalkBack instead.
 */
@Composable
fun OsDockSlot(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    labelAlpha: Float = 1f,
    showLabel: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val color = if (selected) OsTheme.colors.ink else OsTheme.colors.inkFaint
    // The icon plays its moment when the slot becomes the current one, whether by a tap here or by navigation.
    var arrivals by remember { mutableIntStateOf(0) }
    var wasSelected by remember { mutableStateOf(selected) }
    if (selected != wasSelected) {
        wasSelected = selected
        if (selected) arrivals++
    }
    Column(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp)
            .height(60.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            // The name is always the slot's own: the drawn label fades to nothing as the dock slims, and a fully transparent node
            // leaves the accessibility tree, which left TalkBack four unlabelled buttons (critique 2026-10-26).
            .semantics {
                this.selected = selected
                contentDescription = label
            }
            .osFocusRing(interaction, RoundedCornerShape(OsTheme.shape.chip)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            // The current stop shows the Fold family's one saffron detail (idea board 01).
            OsIcon(
                icon,
                contentDescription = null,
                tint = color,
                active = selected,
                play = arrivals,
                modifier = Modifier.size(23.dp),
            )
        }
        if (showLabel) {
            Text(
                text = label,
                color = color,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                maxLines = 1,
                modifier = Modifier
                    // The label's room closes as the label fades, so in the slimmed dock the icon and its dot sit together in
                    // the middle of the bar. Kept open, the icon stood at the top of the bar and the dot at its bottom edge,
                    // with the faded label's gap between them (owner's screenshot, round 4).
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        val gap = DOCK_SLOT_GAP.roundToPx()
                        val shown = labelAlpha.coerceIn(0f, 1f)
                        layout(placeable.width, ((placeable.height + gap) * shown).roundToInt()) {
                            placeable.place(0, (gap * shown).roundToInt())
                        }
                    }
                    // Gone before its room has closed far enough to bring it onto the dot.
                    .graphicsLayer { alpha = labelAlpha * labelAlpha }
                    .clearAndSetSemantics { },
            )
        }
        Spacer(Modifier.height(DOCK_SLOT_GAP))
        Box(
            Modifier
                .size(4.dp)
                .clip(RoundedCornerShape(percent = 50))
                .background(if (selected) color else Color.Transparent),
        )
    }
}

/** The space between a dock stop's icon, its label and its dot. */
private val DOCK_SLOT_GAP = 4.dp

/** How far across the orb its highlight travels for the tilt light's whole range. */
private const val ORB_TILT_TRAVEL = 0.55f

/** The auto-capture countdown ring (FR-CAP-003). */
@Composable
fun CountdownRing(progress: Float, modifier: Modifier = Modifier, size: Dp = 64.dp) {
    CountdownRing(progress = { progress }, modifier = modifier, size = size)
}

/** [CountdownRing] for a progress that changes every frame: [progress] is read while the ring draws, so only the draw repeats. */
@Composable
fun CountdownRing(progress: () -> Float, modifier: Modifier = Modifier, size: Dp = 64.dp) {
    val accent = OsTheme.colors.accentFill
    val track = OsTheme.colors.onGlass
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val stroke = this.size.minDimension * 0.06f
                val radius = this.size.minDimension / 2f - stroke / 2f
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                onDrawBehind {
                    // Read here, in the draw: a moving countdown redraws the ring and recomposes nothing (A13c-040).
                    val clamped = progress().coerceIn(0f, 1f)
                    drawCircle(
                        color = track.copy(alpha = 0.25f),
                        radius = radius,
                        center = center,
                        style = Stroke(width = stroke),
                    )
                    drawArc(
                        color = accent,
                        startAngle = -90f,
                        sweepAngle = 360f * clamped,
                        useCenter = false,
                        topLeft = Offset(center.x - radius, center.y - radius),
                        size = Size(radius * 2, radius * 2),
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }
            },
    )
}

/**
 * The level's bubble (A1-008): a dot that sits in the middle of a ring while the phone is flat, and moves toward the high side as it
 * leans, reaching the ring's edge at full scale. It turns the success colour once the phone is level.
 *
 * [offsetX] and [offsetY] are the dot's place as shares of the ring's radius, each from -1 to 1 (y down); the caller works them out
 * from the tilt. The move is a short ease, and none at all when reduce motion is on.
 */
@Composable
fun LevelBubble(offsetX: Float, offsetY: Float, levelled: Boolean, modifier: Modifier = Modifier) {
    val spec = if (OsTheme.motion.animationsEnabled) tween<Float>(durationMillis = LEVEL_BUBBLE_MILLIS) else snap<Float>()
    val x by animateFloatAsState(targetValue = offsetX, animationSpec = spec, label = "levelBubbleX")
    val y by animateFloatAsState(targetValue = offsetY, animationSpec = spec, label = "levelBubbleY")
    val accent = OsTheme.colors.accentFill
    val success = OsTheme.colors.success
    Box(
        modifier = modifier.drawWithCache {
            val centre = Offset(size.width / 2f, size.height / 2f)
            val dotRadius = BUBBLE_DOT_DP.dp.toPx()
            val ringRadius = size.minDimension / 2f - dotRadius - BUBBLE_RING_INSET_DP.dp.toPx()
            onDrawBehind {
                drawCircle(
                    color = accent.copy(alpha = BUBBLE_RING_ALPHA),
                    radius = ringRadius,
                    center = centre,
                    style = Stroke(width = BUBBLE_RING_STROKE_DP.dp.toPx()),
                )
                drawCircle(
                    color = if (levelled) success else accent,
                    radius = dotRadius,
                    center = Offset(centre.x + x * ringRadius, centre.y + y * ringRadius),
                )
            }
        },
    )
}

private const val LEVEL_BUBBLE_MILLIS = 150
private const val BUBBLE_DOT_DP = 4f
private const val BUBBLE_RING_INSET_DP = 2f
private const val BUBBLE_RING_STROKE_DP = 1f
private const val BUBBLE_RING_ALPHA = 0.5f

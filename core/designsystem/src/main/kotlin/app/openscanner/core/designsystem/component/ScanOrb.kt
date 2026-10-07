// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme
import kotlin.math.cos
import kotlin.math.sin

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
    val morph by animateFloatAsState(
        targetValue = if (pressed) {
            0.82f
        } else if (busy) {
            0.55f
        } else {
            0f
        },
        animationSpec = OsTheme.motion.expressive,
        label = "orbMorph",
    )
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = OsTheme.motion.press,
        label = "orbScale",
    )
    val accent = OsTheme.colors.accent
    val rim = OsTheme.colors.rim
    val onAccent = OsTheme.colors.onAccent
    val shape = RoundedCornerShape(percent = 50)

    Box(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .orbFill(accent = accent, morph = morph)
            .border(width = 1.dp, color = rim, shape = shape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        if (label != null) {
            Text(text = label, color = onAccent, style = MaterialTheme.typography.labelLarge)
        } else {
            ApertureMark(size = size * 0.42f, color = onAccent)
        }
    }
}

/**
 * The orb's fill: a saffron radial gradient whose highlight travels with the morph. Drawn in the
 * draw phase so a press never recomposes the subtree (ARD §6 compose performance rules).
 */
private fun Modifier.orbFill(accent: Color, morph: Float): Modifier = drawWithCache {
    val highlight = Offset(
        x = this.size.width * (0.34f + 0.10f * morph),
        y = this.size.height * (0.28f + 0.06f * morph),
    )
    val brush = Brush.radialGradient(
        colors = listOf(
            accent.copy(alpha = 0.98f),
            accent.copy(alpha = 0.82f),
            accent.copy(alpha = 0.62f),
        ),
        center = highlight,
        radius = this.size.minDimension * (0.98f - 0.10f * morph),
    )
    onDrawBehind { drawRect(brush) }
}

/** The aperture mark: one stroked ring against the orb's fill. */
@Composable
private fun ApertureMark(size: Dp, color: Color) {
    Box(
        Modifier
            .size(size)
            .drawWithCache {
                val stroke = this.size.minDimension * 0.14f
                val radius = this.size.minDimension / 2f - stroke / 2f
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                onDrawBehind {
                    drawCircle(
                        color = color.copy(alpha = 0.55f),
                        radius = radius,
                        center = center,
                        style = Stroke(width = stroke),
                    )
                }
            },
    )
}

/**
 * A dock slot: Library · Scan orb · Settings. Three slots only, and the orb sits above the bar so
 * it is reachable one-handed (FR-UX-004).
 */
@Composable
fun OsDockSlot(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 64.dp, minHeight = 48.dp)
            .clip(RoundedCornerShape(percent = 50))
            .background(if (selected) OsTheme.colors.accentSoft else Color.Transparent)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) OsTheme.colors.accent else OsTheme.colors.onGlassMuted,
            style = MaterialTheme.typography.labelLarge,
        )
    }
}

/** The auto-capture countdown ring (FR-CAP-003). */
@Composable
fun CountdownRing(progress: Float, modifier: Modifier = Modifier, size: Dp = 64.dp) {
    val accent = OsTheme.colors.accent
    val track = OsTheme.colors.onGlass
    val clamped = progress.coerceIn(0f, 1f)
    Box(
        modifier = modifier
            .size(size)
            .drawWithCache {
                val stroke = this.size.minDimension * 0.06f
                val radius = this.size.minDimension / 2f - stroke / 2f
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                onDrawBehind {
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

/** The level/tilt indicator's needle (FR-CAP-007). */
@Composable
fun LevelNeedle(angleDegrees: Float, modifier: Modifier = Modifier) {
    val accent = OsTheme.colors.accent
    Box(
        modifier = modifier.drawWithCache {
            val center = Offset(size.width / 2f, size.height / 2f)
            val radius = size.minDimension * 0.42f
            val radians = Math.toRadians(angleDegrees.toDouble())
            val tip = Offset(
                x = center.x + (radius * cos(radians)).toFloat(),
                y = center.y + (radius * sin(radians)).toFloat(),
            )
            onDrawBehind {
                drawLine(color = accent, start = center, end = tip, strokeWidth = 2f)
            }
        },
    )
}

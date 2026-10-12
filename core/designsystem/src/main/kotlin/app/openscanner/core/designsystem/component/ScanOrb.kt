// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.openscanner.core.designsystem.icon.OsIcons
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
    val look = OrbLook.of(OsTheme.spec.dark)
    val shape = RoundedCornerShape(percent = 50)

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
            .orbFill(look = look, morph = morph)
            .border(width = 1.dp, color = look.rim, shape = shape)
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
            // The board's alphas (.92/.66/.6) assume a blurred backdrop lighting the glass from behind; over the dock's
            // cut-out there is only near-black paper, so the stops are near-opaque to keep the orb as bright.
            stops = listOf(Color(0xFAFFEAB3), Color(0xF0F2B13A), Color(0xE6B06C12)),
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

private fun Modifier.orbFill(look: OrbLook, morph: Float): Modifier = drawWithCache {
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
    // The specular highlight: a soft white ellipse near the top-left, tilted -20 degrees.
    val highlight = Brush.radialGradient(
        colors = listOf(Color.White.copy(alpha = 0.75f), Color.White.copy(alpha = 0f)),
        center = Offset(this.size.width * 0.38f, this.size.height * 0.21f),
        radius = this.size.minDimension * 0.24f,
    )
    onDrawBehind {
        drawRect(brush)
        rotate(-20f, pivot = Offset(this.size.width * 0.38f, this.size.height * 0.21f)) {
            drawOval(
                brush = highlight,
                topLeft = Offset(this.size.width * 0.17f, this.size.height * 0.12f),
                size = Size(this.size.width * 0.42f, this.size.height * 0.2f),
            )
        }
    }
}

/**
 * One slot of the dock: a line icon, its label and a dot under the active one — the board's dock item, in ink
 * rather than saffron (the orb is the dock's one accent).
 */
@Composable
fun OsDockSlot(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    val color = if (selected) OsTheme.colors.ink else OsTheme.colors.inkFaint
    Column(
        modifier = modifier
            .size(width = 64.dp, height = 60.dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            )
            .semantics { this.selected = selected },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(23.dp))
        }
        Text(text = label, color = color, style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp))
        Box(
            Modifier
                .size(4.dp)
                .clip(RoundedCornerShape(percent = 50))
                .background(if (selected) color else Color.Transparent),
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

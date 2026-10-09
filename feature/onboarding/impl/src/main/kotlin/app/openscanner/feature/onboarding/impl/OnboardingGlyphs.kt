// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.onboarding.impl

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.OsTheme

/** The three pictures of the first-run screens, drawn rather than bundled: a padlock, a camera and a page. */
internal enum class Glyph { PRIVACY, CAMERA, PAGE }

@Composable
internal fun OnboardingGlyph(glyph: Glyph, modifier: Modifier = Modifier) {
    val ink = OsTheme.colors.ink
    val accent = OsTheme.colors.accent
    val soft = OsTheme.colors.accentSoft
    Canvas(modifier.size(GLYPH_SIZE.dp)) {
        val stroke = Stroke(width = size.minDimension * 0.045f)
        val w = size.width
        val h = size.height
        drawCircle(color = soft, radius = size.minDimension / 2f)
        when (glyph) {
            Glyph.PRIVACY -> {
                // A padlock: the body, the shackle and the keyhole.
                drawRoundRect(
                    color = ink,
                    topLeft = Offset(w * 0.30f, h * 0.46f),
                    size = Size(w * 0.40f, h * 0.30f),
                    cornerRadius = CornerRadius(w * 0.04f),
                )
                drawArc(
                    color = ink,
                    startAngle = 180f,
                    sweepAngle = 180f,
                    useCenter = false,
                    topLeft = Offset(w * 0.36f, h * 0.24f),
                    size = Size(w * 0.28f, h * 0.44f),
                    style = stroke,
                )
                drawCircle(color = accent, radius = w * 0.035f, center = Offset(w * 0.5f, h * 0.58f))
            }

            Glyph.CAMERA -> {
                drawRoundRect(
                    color = ink,
                    topLeft = Offset(w * 0.22f, h * 0.36f),
                    size = Size(w * 0.56f, h * 0.36f),
                    cornerRadius = CornerRadius(w * 0.05f),
                )
                drawRoundRect(
                    color = ink,
                    topLeft = Offset(w * 0.38f, h * 0.29f),
                    size = Size(w * 0.24f, h * 0.10f),
                    cornerRadius = CornerRadius(w * 0.03f),
                )
                drawCircle(color = Color.White, radius = w * 0.115f, center = Offset(w * 0.5f, h * 0.54f))
                drawCircle(color = accent, radius = w * 0.075f, center = Offset(w * 0.5f, h * 0.54f))
            }

            Glyph.PAGE -> {
                drawRoundRect(
                    color = ink,
                    topLeft = Offset(w * 0.30f, h * 0.22f),
                    size = Size(w * 0.40f, h * 0.56f),
                    cornerRadius = CornerRadius(w * 0.03f),
                )
                for (line in 0 until LINES) {
                    val y = h * (0.34f + line * 0.075f)
                    drawLine(
                        color = Color.White,
                        start = Offset(w * 0.36f, y),
                        end = Offset(w * (if (line == LINES - 1) 0.50f else 0.64f), y),
                        strokeWidth = size.minDimension * 0.022f,
                    )
                }
                // The corner marks of a scan.
                val mark = w * 0.08f
                for ((cx, cy, dx, dy) in listOf(
                    listOf(0.24f, 0.16f, 1f, 1f),
                    listOf(0.76f, 0.16f, -1f, 1f),
                    listOf(0.24f, 0.84f, 1f, -1f),
                    listOf(0.76f, 0.84f, -1f, -1f),
                )) {
                    val x = w * cx
                    val y = h * cy
                    drawLine(accent, Offset(x, y), Offset(x + dx * mark, y), strokeWidth = stroke.width)
                    drawLine(accent, Offset(x, y), Offset(x, y + dy * mark), strokeWidth = stroke.width)
                }
            }
        }
    }
}

private const val GLYPH_SIZE = 168
private const val LINES = 5

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.component

import androidx.compose.ui.graphics.Color
import app.openscanner.core.designsystem.theme.ThemeRegistry
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.test.assertTrue

/**
 * A status badge's text is small (labelSmall, 11 sp), so it needs 4.5:1 against the wash it sits on, on every surface a badge
 * is drawn on, in every theme family. The ACTIVE badge at the old 0.14 wash was 4.24:1 on paper in the Quiet glass light theme.
 */
class StatusBadgeContrastTest {
    private fun luminance(color: Color): Double {
        fun channel(value: Float): Double {
            val c = value.toDouble()
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }

    private fun ratio(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /** Composites a translucent colour over an opaque one. */
    private fun over(top: Color, bottom: Color): Color = Color(
        red = top.red * top.alpha + bottom.red * (1 - top.alpha),
        green = top.green * top.alpha + bottom.green * (1 - top.alpha),
        blue = top.blue * top.alpha + bottom.blue * (1 - top.alpha),
        alpha = 1f,
    )

    @Test
    fun `status badge text clears 4_5 to 1 on every host in every family`() {
        val failures = mutableListOf<String>()
        ThemeRegistry.all.forEach { family ->
            listOf("light" to family.light, "dark" to family.dark).forEach { (variant, colors) ->
                val cardOverBackground = over(colors.card, colors.background)
                val hosts = listOf(
                    "background" to colors.background,
                    "surface" to colors.surface,
                    "card" to cardOverBackground,
                )
                val tones = listOf(
                    BadgeTone.NEUTRAL to colors.inkMuted,
                    BadgeTone.ACTIVE to colors.accent,
                    BadgeTone.SUCCESS to colors.success,
                    BadgeTone.ERROR to colors.error,
                )
                tones.forEach { (tone, text) ->
                    hosts.forEach { (hostName, host) ->
                        // The badge draws its tone at the wash alpha over the host, and its text is the tone on that wash.
                        val wash = over(text.copy(alpha = statusBadgeWashAlpha(tone)), host)
                        val value = ratio(over(text, wash), wash)
                        if (value < 4.5) {
                            failures += "${family.id}/$variant ${tone.name} on $hostName = %.2f:1".format(value)
                        }
                    }
                }
            }
        }

        assertTrue(
            failures.isEmpty(),
            "A status badge's small text must clear 4.5:1 on its wash:\n" + failures.joinToString("\n"),
        )
    }
}

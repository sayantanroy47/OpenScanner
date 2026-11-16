// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import androidx.compose.ui.graphics.Color
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.test.assertTrue

/**
 * Text on glass is readable in every tier and theme (M1 task 1.2-03, FR-UX-009).
 *
 * ## Why this is arithmetic rather than a screenshot
 *
 * A screenshot lane can show that a *specific* string at a *specific* size is legible; it cannot show that a
 * colour pairing is legible in general, and it never will — the pairings that matter are the ones a component
 * assembles at runtime, and the ones that break are the ones nobody photographed. So this computes the WCAG
 * 2.x contrast ratio for the token pairs that actually occur and asserts the 4.5:1 floor for body text and
 * 3:1 for large text and UI edges.
 *
 * **This is the test the plan names, and it is worth having for the pair it would have caught:** the audit in
 * 1.2-03 moved six secondary roles to the design board's values, and `inkFaint` moved *up* in both themes
 * (dark 0.48 → 0.58, light `#6B6152` from ink @ 0.46). Had any of them moved the other way, this fails.
 *
 * ## Contrast against what
 *
 * Against the surface the text is actually drawn on, which for this app is one of three things: the paper
 * (most text), a raised surface (sheets, dialogs), or a glass surface. [GlassTokens] carries the tint, so the
 * glass case is checked against the *composited* glass over the paper — a tint that is 4 % opaque cannot move
 * the ratio much, which is the reason the check is cheap here and would not be on a heavier surface.
 *
 * The glass pairs are excluded from the strict floor where the board deliberately uses a muted role on glass,
 * and that exclusion is stated per pair rather than as a blanket skip: `onGlassMuted` is 0.70 alpha, which is
 * a *secondary* role, and 4.5:1 is a body-text floor.
 */
class ContrastTest {
    /** WCAG 2.x relative luminance. */
    private fun luminance(color: Color): Double {
        fun channel(value: Float): Double {
            val c = value.toDouble()
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }

    /** WCAG 2.x contrast ratio, 1:1 (identical) to 21:1 (black on white). */
    private fun ratio(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /** Composites a translucent colour over an opaque one, which is what "on glass" means. */
    private fun over(top: Color, bottom: Color): Color = Color(
        red = top.red * top.alpha + bottom.red * (1 - top.alpha),
        green = top.green * top.alpha + bottom.green * (1 - top.alpha),
        blue = top.blue * top.alpha + bottom.blue * (1 - top.alpha),
        alpha = 1f,
    )

    private fun families(): List<Pair<String, ColorTokens>> = ThemeRegistry.all.flatMap { family ->
        listOf("${family.id}/light" to family.light, "${family.id}/dark" to family.dark)
    }

    @Test
    fun `body text meets 4_5 to 1 on every surface it is drawn on`() {
        val failures = mutableListOf<String>()
        families().forEach { (name, colors) ->
            // The surfaces body text lands on. `surfaceRaised` is where sheets and dialogs put it; `card`
            // is a low-alpha wash, so it is composited over the background rather than used directly.
            val surfaces = mapOf(
                "background" to colors.background,
                "surface" to colors.surface,
                "surfaceRaised" to colors.surfaceRaised,
                "paper" to colors.paper,
                "card-over-background" to over(colors.card, colors.background),
                "field-over-background" to over(colors.field, colors.background),
            )
            val texts = mapOf(
                "ink" to colors.ink,
                "inkMuted" to colors.inkMuted,
                "inkFaint" to colors.inkFaint,
            )
            surfaces.forEach { (surfaceName, surface) ->
                texts.forEach { (textName, text) ->
                    val value = ratio(text, surface)
                    if (value < 4.5) {
                        failures += "$name: $textName on $surfaceName = %.2f:1".format(value)
                    }
                }
            }
        }

        assertTrue(
            failures.isEmpty(),
            "FR-UX-009 asks for ≥ 4.5:1 for body text. These pairs fall short:\n" +
                failures.joinToString("\n"),
        )
    }

    @Test
    fun `the accent is readable as text and as a fill`() {
        val failures = mutableListOf<String>()
        families().forEach { (name, colors) ->
            // Saffron is the one accent, so it appears both as text on paper and as a fill under `onAccent`.
            // The board's own note is the reason the light theme's accent is a dark ochre while the dark
            // theme's is a bright amber: the same hue cannot do both jobs in both themes.
            val asText = ratio(colors.accent, colors.paper)
            if (asText < 3.0) {
                failures += "$name: accent on paper = %.2f:1 (needs 3:1 for a large-text or UI role)"
                    .format(asText)
            }
            val onFill = ratio(colors.onAccent, colors.accent)
            if (onFill < 4.5) {
                failures += "$name: onAccent on accent = %.2f:1 (needs 4.5:1, it is a label)"
                    .format(onFill)
            }
            // The primary button's fill is the orb's saffron in every theme, and its label is drawn in `onAccentFill`.
            val onButton = ratio(colors.onAccentFill, colors.accentFill)
            if (onButton < 4.5) {
                failures += "$name: onAccentFill on accentFill = %.2f:1 (needs 4.5:1, it is a button's label)"
                    .format(onButton)
            }
        }

        assertTrue(
            failures.isEmpty(),
            "The accent must work as text on paper and as a fill under a label:\n" +
                failures.joinToString("\n"),
        )
    }

    @Test
    fun `status colours are readable on the surfaces they appear on`() {
        val failures = mutableListOf<String>()
        families().forEach { (name, colors) ->
            listOf(
                "error" to colors.error,
                "success" to colors.success,
                "warning" to colors.warning,
            ).forEach { (roleName, role) ->
                listOf("background" to colors.background, "surface" to colors.surface).forEach {
                    (surfaceName, surface) ->
                    val value = ratio(role, surface)
                    if (value < 4.5) {
                        failures += "$name: $roleName on $surfaceName = %.2f:1".format(value)
                    }
                }
            }
            // `onError` sits on `error`, which is what a destructive button looks like.
            val onError = ratio(colors.onError, colors.error)
            if (onError < 4.5) {
                failures += "$name: onError on error = %.2f:1".format(onError)
            }
        }

        assertTrue(
            failures.isEmpty(),
            "A status colour that fails contrast is a status a user cannot read (FR-LIB-008):\n" +
                failures.joinToString("\n"),
        )
    }

    @Test
    fun `text on glass clears the floor at every tier`() {
        val failures = mutableListOf<String>()
        families().forEach { (name, colors) ->
            val dark = name.endsWith("dark")
            GlassTier.entries.forEach { tier ->
                val glass = GlassTokens.forTier(tier, colors, dark)
                // A glass surface floats over the background: its tint composites onto that at the tint's own alpha,
                // and the sheen goes on top. The sheen's brightest stop is the worst case for light text.
                val tinted = over(glass.tint.copy(alpha = glass.tintAlpha), colors.background)
                val composited = glass.sheenStart?.let { over(it, tinted) } ?: tinted
                val primary = ratio(colors.onGlass, composited)
                if (primary < 4.5) {
                    failures += "$name/${tier.name}: onGlass on glass = %.2f:1".format(primary)
                }
                // `onGlassMuted` is a *secondary* role on the board (0.68–0.70 alpha), so it is held to the
                // 3:1 large-text floor rather than to 4.5:1. Stated rather than skipped.
                val muted = ratio(colors.onGlassMuted, composited)
                if (muted < 3.0) {
                    failures += (
                        "$name/${tier.name}: onGlassMuted on glass = %.2f:1 (needs 3:1 as a " +
                            "secondary role)"
                    ).format(muted)
                }
            }
        }

        assertTrue(
            failures.isEmpty(),
            "Glass is where the app puts its most important controls, so its text is the least " +
                "affordable to get wrong (ADR-0011):\n" + failures.joinToString("\n"),
        )
    }

    /**
     * The audit's own guard.
     *
     * 1.2-03 found eight differences between the code and the board, and this test exists so a future 'tidy'
     * cannot quietly walk the secondary roles back to round numbers. It asserts the exact board values for
     * the roles the audit touched — **which is a statement about the board, not about taste**: if the board
     * changes, this changes with it, and a diff here is the reminder to re-read the board.
     */
    @Test
    fun `the audited secondary roles still hold the board's values`() {
        val dark = ThemeRegistry.byId(ThemeRegistry.QUIET_GLASS).dark
        val light = ThemeRegistry.byId(ThemeRegistry.QUIET_GLASS).light

        assertTrue(
            dark.inkMuted.alpha in 0.79f..0.81f,
            "dark inkMuted is the board's --ink2 at 0.80 alpha; found ${dark.inkMuted.alpha}",
        )
        assertTrue(
            dark.inkFaint.alpha in 0.57f..0.59f,
            "dark inkFaint is the board's --ink3 at 0.58 alpha; found ${dark.inkFaint.alpha}",
        )
        assertTrue(
            light.inkMuted == Color(0xFF4B4234),
            "light inkMuted is the board's flat --ink2 #4B4234, not ink at an alpha; found ${light.inkMuted}",
        )
        assertTrue(
            light.inkFaint == Color(0xFF6B6152),
            "light inkFaint is the board's flat --ink3 #6B6152; found ${light.inkFaint}",
        )
        assertTrue(
            dark.onAccent == Color(0xFF2A1A00),
            "dark onAccent is the board's --accink #2A1A00; found ${dark.onAccent}",
        )
        assertTrue(
            light.onAccent == Color(0xFFFFFFFF),
            "light onAccent is the board's --accink #FFFFFF; found ${light.onAccent}",
        )
    }
}

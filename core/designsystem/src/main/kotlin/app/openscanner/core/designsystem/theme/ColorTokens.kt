// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import androidx.compose.ui.graphics.Color

/**
 * Semantic colour roles (ADR-0015).
 *
 * Components read these roles, never hex values; Konsist enforces that (no colour literals outside
 * this package). A theme is therefore pure data and a new theme touches no screen.
 */
data class ColorTokens(
    /** The page substrate — what a scanned page looks like sitting on the app. */
    val paper: Color,
    /** Text and icons on [paper]. */
    val ink: Color,
    /** Secondary text: metadata, captions, timestamps. */
    val inkMuted: Color,
    /** Tertiary text: hints, disabled labels. */
    val inkFaint: Color,
    /** The single brand accent. Saffron. */
    val accent: Color,
    /** Content drawn on top of [accent]. */
    val onAccent: Color,
    /** A quiet fill for accent-tinted surfaces (chips, selected rows). */
    val accentSoft: Color,
    /** The app background behind paper surfaces. */
    val background: Color,
    /** Grouping surface on top of [background]: cards, sheets, list sections. */
    val surface: Color,
    /** A raised surface: menus, dialogs, the dock. */
    val surfaceRaised: Color,
    /**
     * A text-input fill (the board's `--field`).
     *
     * Distinct from [surface] because an input is *recessed* where a card is raised: the board draws a field
     * as a lighter wash in dark mode and a darker one in light, which is the opposite direction from
     * [surfaceRaised] in both themes. Reusing either would have made the search field read as a card.
     */
    val field: Color,
    /**
     * A card fill (the board's `--card`).
     *
     * Distinct from [surface] for the same reason: the board's card is a wash of the theme's ink at low alpha
     * rather than a flat tone, so it picks up the paper underneath.
     */
    val card: Color,
    /** Hairline dividers and outlines. */
    val outline: Color,
    /** The scrim behind sheets, dialogs and the crop editor. */
    val scrim: Color,
    /** Text and icons on top of glass surfaces. */
    val onGlass: Color,
    val onGlassMuted: Color,
    /** The light rim along the top edge of a glass surface (ADR-0011). */
    val rim: Color,
    /** Errors, failed OCR, destructive actions. */
    val error: Color,
    val onError: Color,
    /** Success: processing done, saved. */
    val success: Color,
    /** Warning: quality gate, low storage. */
    val warning: Color,
    /**
     * The fill of the primary button: the Scan orb's saffron, in every theme. In a dark theme that is [accent] itself. In a light
     * theme [accent] is a dark amber, chosen so accent-coloured text reads on paper; as a button's fill it was a flat brown beside
     * the luminous orb, so the light themes name their own saffron here (owner, 1.0.0).
     */
    val accentFill: Color = accent,
    /** Content drawn on top of [accentFill]. */
    val onAccentFill: Color = onAccent,
) {
    /** Text contrast helper used by the contrast test (FR-UX-009: ≥ 4.5:1). */
    fun contrastRatio(foreground: Color, background: Color): Float = contrastOf(foreground, background)
}

internal fun contrastOf(a: Color, b: Color): Float {
    val la = a.relativeLuminance()
    val lb = b.relativeLuminance()
    val lighter = maxOf(la, lb)
    val darker = minOf(la, lb)
    return (lighter + 0.05f) / (darker + 0.05f)
}

/** WCAG relative luminance of an sRGB colour. */
internal fun Color.relativeLuminance(): Float {
    fun linear(channel: Float): Float =
        if (channel <= 0.04045f) channel / 12.92f else ((channel + 0.055f) / 1.055f).pow(2.4f)
    return 0.2126f * linear(red) + 0.7152f * linear(green) + 0.0722f * linear(blue)
}

private fun Float.pow(exponent: Float): Float = kotlin.math.exp(exponent * kotlin.math.ln(this))

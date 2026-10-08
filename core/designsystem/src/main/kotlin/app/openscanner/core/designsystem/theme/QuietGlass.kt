// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import androidx.compose.ui.graphics.Color

/**
 * Quiet glass — the v1.0 theme family (PRD §12, ADR-0015).
 *
 * Two variants of one family: warm graphite dark and warm off-white light. A theme is pure data, so
 * adding a family later is one `ThemeSpec` in one module and no screen changes.
 */
internal object QuietGlassDark {
    // Exactly the pinned §12 palette.
    val Saffron = Color(0xFFF2B13A)
    val Paper = Color(0xFF161412)
    val Ink = Color(0xFFF5F0E8)

    val colors = ColorTokens(
        paper = Paper,
        ink = Ink,
        inkMuted = Ink.copy(alpha = 0.72f),
        inkFaint = Ink.copy(alpha = 0.48f),
        accent = Saffron,
        onAccent = Color(0xFF231A08),
        accentSoft = Saffron.copy(alpha = 0.16f),
        background = Color(0xFF0F0E0D),
        surface = Color(0xFF1B1917),
        surfaceRaised = Color(0xFF232019),
        outline = Ink.copy(alpha = 0.14f),
        scrim = Color(0xCC0A0908),
        onGlass = Ink,
        onGlassMuted = Ink.copy(alpha = 0.70f),
        rim = Color(0x33FFF8EC),
        error = Color(0xFFFF8A7A),
        onError = Color(0xFF2A0B06),
        success = Color(0xFF9BD3A0),
        warning = Color(0xFFF0C36B),
    )
}

internal object QuietGlassLight {
    // Exactly the pinned §12 palette.
    val Saffron = Color(0xFF955A09)
    val Paper = Color(0xFFF3EFE7)
    val Ink = Color(0xFF221C14)

    val colors = ColorTokens(
        paper = Paper,
        ink = Ink,
        inkMuted = Ink.copy(alpha = 0.70f),
        inkFaint = Ink.copy(alpha = 0.46f),
        accent = Saffron,
        onAccent = Color(0xFFFFF8EC),
        accentSoft = Saffron.copy(alpha = 0.14f),
        background = Color(0xFFF7F4EE),
        surface = Color(0xFFFDFBF7),
        surfaceRaised = Color(0xFFFFFDF9),
        outline = Ink.copy(alpha = 0.14f),
        scrim = Color(0x8C20180F),
        onGlass = Ink,
        onGlassMuted = Ink.copy(alpha = 0.68f),
        rim = Color(0x66FFFFFF),
        error = Color(0xFF9C2F1C),
        onError = Color(0xFFFFF6F3),
        success = Color(0xFF2E6B36),
        warning = Color(0xFF7A5410),
    )
}

/**
 * The theme registry (ADR-0015). Themes are registered here; the settings UI lists
 * whatever is registered, which is why a second family needs no picker code.
 */
object ThemeRegistry {
    const val QUIET_GLASS = "quiet_glass"

    private val families: List<ThemeFamily> = listOf(
        ThemeFamily(
            id = QUIET_GLASS,
            displayNameKey = "theme_quiet_glass",
            light = QuietGlassLight.colors,
            dark = QuietGlassDark.colors,
            isDefault = true,
        ),
    )

    val all: List<ThemeFamily> get() = families

    fun default(): ThemeFamily = families.first { it.isDefault }

    fun byId(id: String): ThemeFamily = families.firstOrNull { it.id == id } ?: default()

    /** True once more than one family exists; the settings picker only appears then. */
    val hasChoice: Boolean get() = families.size > 1
}

/**
 * One theme family: a light and a dark variant of the same visual language.
 *
 * The camera always uses the dark variant, whatever the app theme is (PRD §12).
 */
data class ThemeFamily(
    val id: String,
    val displayNameKey: String,
    val light: ColorTokens,
    val dark: ColorTokens,
    val isDefault: Boolean = false,
    /**
     * The paper surface per variant (1.2-02).
     *
     * It lives on the family rather than on [OsThemeSpec]'s defaults because the texture is part of the
     * theme's *look*: warm graphite stock in dark, warm off-white in light. A second family would bring its
     * own two, and nothing else would change.
     */
    val lightPaper: PaperTokens = PaperTokens.light(),
    val darkPaper: PaperTokens = PaperTokens.dark(),
) {
    /** The variant to draw: the dark one when [useDark] is true, the light one otherwise. */
    fun variant(useDark: Boolean): ColorTokens = if (useDark) dark else light

    /** The paper tokens for the variant; mirrors [variant]. */
    fun paper(useDark: Boolean): PaperTokens = if (useDark) darkPaper else lightPaper
}

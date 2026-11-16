// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import androidx.compose.ui.graphics.Color

/**
 * Quiet glass — the v1.0 theme family (PRD §12, ADR-0015).
 *
 * Two variants of one family: warm graphite dark and warm off-white light. A theme is pure data, so
 * adding a family later is one `ThemeSpec` in one module and no screen changes.
 *
 * ## Audited against the design board (M1 task 1.2-03)
 *
 * **Every value below is transcribed from `DesignSystem.dc.html`'s own custom properties** — `--paper`,
 * `--ink`, `--ink2`, `--ink3`, `--hair`, `--field`, `--card`, `--acc`, `--accink`, `--rim`, `--scrim` — so
 * "the tokens match the board" is a statement about two files rather than an impression. The audit found and
 * fixed **eight** differences, all of them in the *secondary* roles, which is exactly where a mismatch
 * survives review because the accent and the paper are the values everybody checks:
 *
 * | Role | Board | Was |
 * |---|---|---|
 * | dark `inkMuted` | ink @ **0.80** | ink @ 0.72 |
 * | dark `inkFaint` | ink @ **0.58** | ink @ 0.48 |
 * | dark `onAccent` | **#2A1A00** | #231A08 |
 * | dark `outline` | white @ **0.09** | ink @ 0.14 |
 * | dark `rim` | white @ **0.11** | #33FFF8EC (white @ 0.20, warm) |
 * | light `inkMuted` | **#4B4234** | ink @ 0.70 |
 * | light `inkFaint` | **#6B6152** | ink @ 0.46 |
 * | light `onAccent` | **#FFFFFF** | #FFF8EC |
 *
 * Plus `outline` in light (board: ink @ 0.10, was 0.14) and two roles the board names and the code did not
 * have at all: `--field` and `--card`, added to [ColorTokens] because an input is *recessed* where a card is
 * raised, and the board draws them in opposite directions in both themes.
 *
 * The light variant's secondary roles are **flat colours on the board, not alpha over ink**, and that is a
 * real difference rather than a transcription detail: `#4B4234` over warm paper and `#221C14` at 70 % are
 * visibly different values, and the board's is the one that was signed off.
 */
internal object QuietGlassDark {
    // Exactly the pinned §12 palette.
    val Saffron = Color(0xFFF2B13A)
    val Paper = Color(0xFF161412)
    val Ink = Color(0xFFF5F0E8)

    val colors = ColorTokens(
        paper = Paper,
        ink = Ink,
        inkMuted = Ink.copy(alpha = 0.80f),
        inkFaint = Ink.copy(alpha = 0.58f),
        accent = Saffron,
        onAccent = Color(0xFF2A1A00),
        accentSoft = Saffron.copy(alpha = 0.16f),
        background = Color(0xFF0F0E0D),
        surface = Color(0xFF1B1917),
        surfaceRaised = Color(0xFF232019),
        field = Color(0x0FFFFFFF),
        card = Color(0x09FFFFFF),
        outline = Color(0x17FFFFFF),
        scrim = Color(0x99080706),
        onGlass = Ink,
        onGlassMuted = Ink.copy(alpha = 0.70f),
        rim = Color(0x1CFFFFFF),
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
        inkMuted = Color(0xFF4B4234),
        inkFaint = Color(0xFF6B6152),
        accent = Saffron,
        onAccent = Color(0xFFFFFFFF),
        accentFill = Color(0xFFF2B648),
        onAccentFill = Color(0xFF2A1A00),
        accentSoft = Saffron.copy(alpha = 0.14f),
        background = Color(0xFFF7F4EE),
        surface = Color(0xFFFDFBF7),
        surfaceRaised = Color(0xFFFFFDF9),
        field = Color(0x0D281E0F),
        card = Color(0x99FFFFFF),
        outline = Color(0x1A281E0F),
        scrim = Color(0x99F3EFE7),
        onGlass = Ink,
        onGlassMuted = Ink.copy(alpha = 0.68f),
        rim = Color(0xF2FFFFFF),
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
    const val LAMPLIGHT = "lamplight"
    const val INK = "ink"
    const val LINEN = "linen"

    private val families: List<ThemeFamily> = listOf(
        ThemeFamily(
            id = QUIET_GLASS,
            displayNameKey = "theme_quiet_glass",
            light = QuietGlassLight.colors,
            dark = QuietGlassDark.colors,
            isDefault = true,
        ),
        // Idea board 29. The paper is the same two tiles, shifted channel by channel: warmer and dimmer for Lamplight,
        // cooler for Linen. Ink draws no texture at all, so its black is the panel's own black.
        ThemeFamily(
            id = LAMPLIGHT,
            displayNameKey = "theme_lamplight",
            light = LamplightLight.colors,
            dark = LamplightDark.colors,
            lightPaper = PaperTokens.light().copy(channelScale = floatArrayOf(1.0f, 0.955f, 0.86f), lampAlpha = 0.12f),
            darkPaper = PaperTokens.dark().copy(channelScale = floatArrayOf(0.82f, 0.7f, 0.56f), lampAlpha = 0.16f),
        ),
        ThemeFamily(
            id = INK,
            displayNameKey = "theme_ink",
            light = InkLight.colors,
            dark = InkDark.colors,
            lightPaper = PaperTokens(),
            darkPaper = PaperTokens(),
        ),
        ThemeFamily(
            id = LINEN,
            displayNameKey = "theme_linen",
            light = LinenLight.colors,
            dark = LinenDark.colors,
            lightPaper = PaperTokens.light().copy(
                channelScale = floatArrayOf(0.985f, 1.025f, 1.065f),
                lampAlpha = 0.06f,
            ),
            darkPaper = PaperTokens.dark().copy(channelScale = floatArrayOf(0.88f, 1.05f, 1.22f), lampAlpha = 0.06f),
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

/**
 * The ink for a mark drawn on a white page picture, in either theme: the light theme's ink. A scan's paper stays white in the dark
 * theme, so a control laid on it cannot take the theme's own ink, which is light there.
 */
val InkOnWhitePaper: Color = QuietGlassLight.Ink

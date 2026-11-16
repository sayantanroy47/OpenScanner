// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import androidx.compose.ui.graphics.Color

/**
 * The three families beside Quiet glass (idea board 29). Each is a light and a dark variant of one look, so the
 * Theme setting (System, Dark, Light) keeps working whichever family is chosen.
 *
 * - **Lamplight**: warm and dim for reading at night; its light variant is sepia card.
 * - **Ink**: the most contrast the screen can give; true black for OLED, plain white by day. No paper texture.
 * - **Linen**: cool daylight paper; its dark variant is blue-grey slate.
 *
 * Every pair here passes `ContrastTest` like Quiet glass does: 4.5:1 for all text roles on every surface, 3:1 for the
 * accent as text, 4.5:1 for labels on the accent.
 */
internal object LamplightDark {
    private val Ink = Color(0xFFEBDCC4)
    private val Glow = Color(0xFFFFDCAA)
    val colors = ColorTokens(
        paper = Color(0xFF110D09),
        ink = Ink,
        inkMuted = Ink.copy(alpha = 0.82f),
        inkFaint = Ink.copy(alpha = 0.62f),
        accent = Color(0xFFE3A445),
        onAccent = Color(0xFF251500),
        accentSoft = Color(0xFFE3A445).copy(alpha = 0.16f),
        background = Color(0xFF0C0907),
        surface = Color(0xFF17120D),
        surfaceRaised = Color(0xFF1E1711),
        field = Glow.copy(alpha = 0.06f),
        card = Glow.copy(alpha = 0.035f),
        outline = Glow.copy(alpha = 0.10f),
        scrim = Color(0xB30C0907),
        onGlass = Ink,
        onGlassMuted = Ink.copy(alpha = 0.72f),
        rim = Color(0x1FFFE6BE),
        error = Color(0xFFF08C76),
        onError = Color(0xFF2A0B06),
        success = Color(0xFFA6CFA0),
        warning = Color(0xFFEBC16E),
    )
}

internal object LamplightLight {
    private val Ink = Color(0xFF2A1E12)
    val colors = ColorTokens(
        paper = Color(0xFFEFE3CC),
        ink = Ink,
        inkMuted = Color(0xFF4E3E2C),
        inkFaint = Color(0xFF67553F),
        accent = Color(0xFF8A4F06),
        onAccent = Color(0xFFFFFFFF),
        accentFill = Color(0xFFF2B648),
        onAccentFill = Color(0xFF2A1A00),
        accentSoft = Color(0xFF8A4F06).copy(alpha = 0.14f),
        background = Color(0xFFF3E9D6),
        surface = Color(0xFFF8F0E1),
        surfaceRaised = Color(0xFFFBF5EA),
        field = Color(0x0F3C280F),
        card = Color(0x8CFFFAF0),
        outline = Color(0x1F3C280F),
        scrim = Color(0x9EEFE3CC),
        onGlass = Ink,
        onGlassMuted = Ink.copy(alpha = 0.70f),
        rim = Color(0xE6FFFFFF),
        error = Color(0xFF962A16),
        onError = Color(0xFFFFF6F3),
        success = Color(0xFF2B6331),
        warning = Color(0xFF6F4B0C),
    )
}

internal object InkDark {
    private val Ink = Color(0xFFF7F4EE)
    val colors = ColorTokens(
        paper = Color(0xFF000000),
        ink = Ink,
        inkMuted = Ink.copy(alpha = 0.82f),
        inkFaint = Ink.copy(alpha = 0.62f),
        accent = Color(0xFFF2B13A),
        onAccent = Color(0xFF241600),
        accentSoft = Color(0xFFF2B13A).copy(alpha = 0.16f),
        background = Color(0xFF000000),
        surface = Color(0xFF0A0A0A),
        surfaceRaised = Color(0xFF121212),
        field = Color(0x12FFFFFF),
        card = Color(0x0AFFFFFF),
        outline = Color(0x1FFFFFFF),
        scrim = Color(0xCC000000),
        onGlass = Ink,
        onGlassMuted = Ink.copy(alpha = 0.72f),
        rim = Color(0x24FFFFFF),
        error = Color(0xFFFF8A7A),
        onError = Color(0xFF2A0B06),
        success = Color(0xFF9BD3A0),
        warning = Color(0xFFF0C36B),
    )
}

internal object InkLight {
    private val Ink = Color(0xFF0E0C0A)
    val colors = ColorTokens(
        paper = Color(0xFFFFFFFF),
        ink = Ink,
        inkMuted = Color(0xFF33302B),
        inkFaint = Color(0xFF4F4A43),
        accent = Color(0xFF8A5207),
        onAccent = Color(0xFFFFFFFF),
        accentFill = Color(0xFFF2B648),
        onAccentFill = Color(0xFF2A1A00),
        accentSoft = Color(0xFF8A5207).copy(alpha = 0.12f),
        background = Color(0xFFFFFFFF),
        surface = Color(0xFFFAFAFA),
        surfaceRaised = Color(0xFFFFFFFF),
        field = Color(0x0D0E0C0A),
        card = Color(0x99FFFFFF),
        outline = Color(0x240E0C0A),
        scrim = Color(0xA8FFFFFF),
        onGlass = Ink,
        onGlassMuted = Ink.copy(alpha = 0.70f),
        rim = Color(0xF2FFFFFF),
        error = Color(0xFF9C2F1C),
        onError = Color(0xFFFFF6F3),
        success = Color(0xFF2E6B36),
        warning = Color(0xFF7A5410),
    )
}

internal object LinenLight {
    private val Ink = Color(0xFF1A1F1C)
    val colors = ColorTokens(
        paper = Color(0xFFEDF0EC),
        ink = Ink,
        inkMuted = Color(0xFF3E4641),
        inkFaint = Color(0xFF59625C),
        accent = Color(0xFF8C5508),
        onAccent = Color(0xFFFFFFFF),
        accentFill = Color(0xFFF2B648),
        onAccentFill = Color(0xFF2A1A00),
        accentSoft = Color(0xFF8C5508).copy(alpha = 0.13f),
        background = Color(0xFFF2F4F1),
        surface = Color(0xFFF9FAF8),
        surfaceRaised = Color(0xFFFFFFFF),
        field = Color(0x0D141E19),
        card = Color(0x99FFFFFF),
        outline = Color(0x1C141E19),
        scrim = Color(0x9EEDF0EC),
        onGlass = Ink,
        onGlassMuted = Ink.copy(alpha = 0.68f),
        rim = Color(0xF2FFFFFF),
        error = Color(0xFF9C2F1C),
        onError = Color(0xFFFFF6F3),
        success = Color(0xFF2E6B36),
        warning = Color(0xFF7A5410),
    )
}

internal object LinenDark {
    private val Ink = Color(0xFFEDF1F0)
    val colors = ColorTokens(
        paper = Color(0xFF121618),
        ink = Ink,
        inkMuted = Ink.copy(alpha = 0.80f),
        inkFaint = Ink.copy(alpha = 0.60f),
        accent = Color(0xFFF2B13A),
        onAccent = Color(0xFF2A1A00),
        accentSoft = Color(0xFFF2B13A).copy(alpha = 0.16f),
        background = Color(0xFF0D1012),
        surface = Color(0xFF171B1E),
        surfaceRaised = Color(0xFF1D2226),
        field = Color(0x0FFFFFFF),
        card = Color(0x09FFFFFF),
        outline = Color(0x17FFFFFF),
        scrim = Color(0x99060809),
        onGlass = Ink,
        onGlassMuted = Ink.copy(alpha = 0.70f),
        rim = Color(0x1CFFFFFF),
        error = Color(0xFFFF8A7A),
        onError = Color(0xFF2A0B06),
        success = Color(0xFF9BD3A0),
        warning = Color(0xFFF0C36B),
    )
}

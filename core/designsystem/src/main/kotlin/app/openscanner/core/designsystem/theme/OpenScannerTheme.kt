// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp

/*
 * The app theme: resolves an [OsThemeSpec] and maps it onto Material 3 so Material components follow
 * our tokens instead of their own defaults (ADR-0015).
 */

/**
 * The best glass this device can draw, for a caller that does not choose a tier. The default used to be FULL, which put the
 * blur on a phone below Android 12 for any caller that left the parameter out; the ceiling is what the device can render.
 */
fun deviceGlassCeiling(): GlassTier = GlassPolicy(
    apiLevel = Build.VERSION.SDK_INT,
    batterySaver = false,
    reducedTransparency = false,
    lowRamDevice = false,
    userPreference = GlassTierPreference.AUTO,
).resolve()

@Composable
fun OpenScannerTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    themeFamily: String = ThemeRegistry.QUIET_GLASS,
    glassTier: GlassTier = deviceGlassCeiling(),
    reduceMotion: Boolean = false,
    forceDark: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val systemDark = forceDark ?: isSystemInDarkTheme()
    val spec = remember(themeMode, themeFamily, glassTier, reduceMotion, systemDark) {
        ThemeResolver.resolve(
            themeMode = themeMode,
            familyId = themeFamily,
            systemDark = systemDark,
            glass = glassTier,
            reduceMotion = reduceMotion,
        )
    }
    ThemedContent(spec, content)
}

/** The theme in a fixed variant; used by the camera (always dark) and by screenshot tests. */
@Composable
fun OpenScannerThemeForced(
    dark: Boolean,
    glassTier: GlassTier = deviceGlassCeiling(),
    reduceMotion: Boolean = false,
    content: @Composable () -> Unit,
) {
    OpenScannerTheme(
        themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT,
        glassTier = glassTier,
        reduceMotion = reduceMotion,
        forceDark = dark,
        content = content,
    )
}

@Composable
private fun ThemedContent(spec: OsThemeSpec, content: @Composable () -> Unit) {
    ProvideOsTheme(spec) {
        val selectionColors = remember(spec.colors.accent) {
            TextSelectionColors(
                handleColor = spec.colors.accent,
                backgroundColor = spec.colors.accent.copy(alpha = 0.28f),
            )
        }
        CompositionLocalProvider(LocalTextSelectionColors provides selectionColors) {
            MaterialTheme(
                colorScheme = remember(spec.colors, spec.dark) { spec.colors.toMaterialScheme(spec.dark) },
                typography = remember(spec.type) { spec.type.materialTypography() },
                shapes = remember(spec.shape) { spec.shape.toMaterialShapes() },
                content = content,
            )
        }
    }
}

internal fun ColorTokens.toMaterialScheme(dark: Boolean): ColorScheme {
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        // Material's widgets fill with `primary` (a slider's track, a ticked box, a spinner, the chosen day of a date picker), so it
        // is the fill saffron. Text in the accent colour is drawn by this design system's own components with `accent`.
        primary = accentFill,
        onPrimary = onAccentFill,
        primaryContainer = accentSoft,
        onPrimaryContainer = ink,
        secondary = inkMuted,
        onSecondary = paper,
        secondaryContainer = surfaceRaised,
        onSecondaryContainer = ink,
        tertiary = accent,
        onTertiary = onAccent,
        background = background,
        onBackground = ink,
        surface = surface,
        onSurface = ink,
        surfaceVariant = surfaceRaised,
        onSurfaceVariant = inkMuted,
        surfaceContainer = surface,
        surfaceContainerHigh = surfaceRaised,
        surfaceContainerHighest = surfaceRaised,
        surfaceContainerLow = surface,
        surfaceContainerLowest = background,
        surfaceBright = surfaceRaised,
        surfaceDim = background,
        outline = outline,
        outlineVariant = outline.copy(alpha = outline.alpha * 0.6f),
        error = error,
        onError = onError,
        errorContainer = error.copy(alpha = 0.18f),
        onErrorContainer = error,
        scrim = scrim,
        inverseSurface = ink,
        inverseOnSurface = paper,
        inversePrimary = accent,
    )
}

internal fun ShapeTokens.toMaterialShapes(): Shapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(chip),
    medium = RoundedCornerShape(card),
    large = RoundedCornerShape(panel),
    extraLarge = RoundedCornerShape(sheet),
)

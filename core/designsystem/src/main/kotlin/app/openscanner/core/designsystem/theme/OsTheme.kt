// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf

/** Everything a screen needs to draw itself (ADR-0015). */
@Immutable
data class OsThemeSpec(
    val familyId: String,
    val dark: Boolean,
    val colors: ColorTokens,
    val type: TypeTokens,
    val shape: ShapeTokens,
    val motion: MotionTokens,
    val glass: GlassTokens,
    val paper: PaperTokens,
) {
    /** The camera always uses the family's dark variant (PRD §12). */
    val cameraColors: ColorTokens
        get() = if (dark) colors else ThemeRegistry.byId(familyId).dark
}

/**
 * The inputs the glass resolver needs that are not Compose state (ADR-0011, FR-UX-018).
 */
data class GlassPolicy(
    val apiLevel: Int,
    val batterySaver: Boolean,
    val reducedTransparency: Boolean,
    val lowRamDevice: Boolean,
    val userPreference: GlassTierPreference,
) {
    /** The best tier this device and its current state can render. */
    fun ceiling(): GlassTier = when {
        reducedTransparency || batterySaver || lowRamDevice -> GlassTier.FROSTED
        apiLevel >= 33 -> GlassTier.FULL
        apiLevel >= 31 -> GlassTier.REDUCED
        else -> GlassTier.FROSTED
    }

    /**
     * Picks the tier. The user's setting can lower the tier but never raise it above [ceiling],
     * which is what "the app also picks Reduced or Frosted on its own" means in FR-UX-018.
     *
     * The tiers are ordered best first (FULL, REDUCED, FROSTED), so the lower-quality of the two is the one with the
     * larger ordinal. This was `minOf`, which let a FULL request through on a device whose ceiling is FROSTED: an
     * API 30 phone asking for "Full" got the blur it cannot render.
     */
    fun resolve(): GlassTier {
        val ceiling = ceiling()
        val requested = userPreference.requestedTier ?: return ceiling
        return maxOf(requested.ordinal, ceiling.ordinal).let { GlassTier.entries[it] }
    }
}

/**
 * Turns the user's choices plus the system state into a concrete [OsThemeSpec].
 *
 * Themes are data, so this object never grows a branch per theme (ADR-0015).
 */
object ThemeResolver {
    fun resolve(
        themeMode: ThemeMode,
        familyId: String,
        systemDark: Boolean,
        glass: GlassTier,
        reduceMotion: Boolean,
        type: TypeTokens = TypeTokens(),
        shape: ShapeTokens = ShapeTokens(),
        motion: MotionTokens = MotionTokens(),
    ): OsThemeSpec {
        val dark = when (themeMode) {
            ThemeMode.SYSTEM -> systemDark
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
        }
        val family = ThemeRegistry.byId(familyId)
        val colors = family.variant(dark)
        return OsThemeSpec(
            familyId = family.id,
            dark = dark,
            colors = colors,
            type = type,
            shape = shape,
            motion = if (reduceMotion) motion.reduced() else motion,
            glass = GlassTokens.forTier(glass, colors, dark),
            paper = family.paper(dark),
        )
    }

    /** Convenience overload for callers that have a user preference and a device state. */
    fun resolve(
        themeMode: ThemeMode,
        familyId: String,
        systemDark: Boolean,
        policy: GlassPolicy,
        reduceMotion: Boolean,
    ): OsThemeSpec = resolve(
        themeMode = themeMode,
        familyId = familyId,
        systemDark = systemDark,
        glass = policy.resolve(),
        reduceMotion = reduceMotion,
    )

    /**
     * The paper tokens the resolved variant should use.
     *
     * Exposed because a caller that resolves a theme **without** going through [resolve] — a screenshot
     * test building an [OsThemeSpec] by hand, or a preview — would otherwise get the light texture in dark
     * mode and never notice: a 5 % grain is not something a reviewer spots in a diff.
     */
    fun paperFor(familyId: String, dark: Boolean): PaperTokens =
        ThemeRegistry.byId(familyId).paper(dark)
}

/**
 * The theme, available to every composable.
 *
 * `staticCompositionLocalOf` is deliberate: the theme changes rarely and reading it must not
 * invalidate large subtrees more than necessary.
 */
val LocalOsTheme = staticCompositionLocalOf<OsThemeSpec> {
    error("No OsTheme provided. Wrap the UI in OpenScannerTheme.")
}

/** The resolved glass tier, so a screen can see which tier it actually got. */
val LocalGlassTier = compositionLocalOf { deviceGlassCeiling() }

/** `OsTheme.colors.accent` — the only way a component reads a colour (§3.4). */
object OsTheme {
    val spec: OsThemeSpec

        @Composable
        @ReadOnlyComposable
        get() = LocalOsTheme.current

    val colors: ColorTokens

        @Composable
        @ReadOnlyComposable
        get() = LocalOsTheme.current.colors

    val type: TypeTokens

        @Composable
        @ReadOnlyComposable
        get() = LocalOsTheme.current.type

    val shape: ShapeTokens

        @Composable
        @ReadOnlyComposable
        get() = LocalOsTheme.current.shape

    val motion: MotionTokens

        @Composable
        @ReadOnlyComposable
        get() = LocalOsTheme.current.motion

    val glass: GlassTokens

        @Composable
        @ReadOnlyComposable
        get() = LocalOsTheme.current.glass

    val paper: PaperTokens

        @Composable
        @ReadOnlyComposable
        get() = LocalOsTheme.current.paper

    val isDark: Boolean

        @Composable
        @ReadOnlyComposable
        get() = LocalOsTheme.current.dark
}

/**
 * True when motion should play (FR-UX-001).
 *
 * **This used to read `motion.scrimMillis > 0`**, which is a duration standing in for a different question —
 * true today, and silently *false* for any theme that zeroed a scrim duration for its own reasons. It now
 * reads the flag that means what it says, and the motion pieces read the same one, so there is exactly one
 * answer to "is motion on" in the app.
 */
@Composable
@ReadOnlyComposable
fun motionEnabled(): Boolean = LocalOsTheme.current.motion.animationsEnabled

/** Provides a resolved theme to [content]; used by the app shell and by screenshot tests. */
@Composable
fun ProvideOsTheme(spec: OsThemeSpec, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalOsTheme provides spec,
        LocalGlassTier provides spec.glass.tier,
        content = content,
    )
}

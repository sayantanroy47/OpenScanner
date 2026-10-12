// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.GlassTokens
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.OsThemeSpec
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource

/**
 * The glass source state, re-exported so a screen can hold it without importing Haze: the whole
 * point of `GlassSurface` is that Haze stays behind one component (ADR-0011).
 */
typealias GlassState = dev.chrisbanes.haze.HazeState

/** Creates the state the content and the glass surfaces share. */
@Composable
fun rememberGlassState(): GlassState = dev.chrisbanes.haze.rememberHazeState()

/**
 * Marks the content that a [GlassSurface] blurs. Put this on the scrolling content, then place the
 * glass surfaces on top with the same state.
 */
fun Modifier.glassSource(state: GlassState): Modifier = hazeSource(state = state)

/**
 * One glass surface.
 *
 * Haze sits *behind* this component so a tier change or a Haze upgrade never reaches a screen. The
 * rules the app follows everywhere:
 *
 * - at most 3–4 glass surfaces per screen (dock, Scan orb, resume card, sheet);
 * - the camera controls always use the frosted tier, over the live viewfinder;
 * - a user's setting can lower the tier, never raise it above what the device supports.
 *
 * @param tierOverride used by the camera controls, which are always frosted.
 * @param colorOverride a tint other than the theme's, e.g. the saffron orb.
 */
@Composable
fun GlassSurface(
    state: GlassState,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(OsTheme.shape.panel),
    tierOverride: GlassTier? = null,
    colorOverride: Color? = null,
    borderWidth: Dp = 1.dp,
    content: @Composable BoxScope.() -> Unit,
) {
    val spec = OsTheme.spec
    val requestedTier = tierOverride ?: spec.glass.tier
    val resolved = remember(requestedTier, spec.colors, spec.dark, colorOverride) {
        val base = GlassTokens.forTier(requestedTier, spec.colors, spec.dark)
        if (colorOverride != null) base.copy(tint = colorOverride) else base
    }

    val blurModifier = if (resolved.blurs) {
        Modifier.hazeBlur(
            input = HazeInput.Backdrop(HazeInput.Sources(state)),
            style = HazeBlurStyle {
                blurRadius(resolved.blurRadius)
                noiseFactor(resolved.grainAlpha)
                // The tint goes in with its alpha. Passing the opaque colour (as the first build did) turned every
                // glass surface into a solid slab — a white dock in light mode, a brown one in dark.
                backgroundColor(resolved.tint.copy(alpha = resolved.tintAlpha))
                // Saturation is a colour-matrix effect; 1.0 leaves the blurred input untouched.
                if (resolved.saturation != 1f) {
                    colorEffects(
                        listOf(
                            dev.chrisbanes.haze.blur.HazeColorEffect.colorFilter(
                                ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(resolved.saturation) }),
                            ),
                        ),
                    )
                }
            },
        )
    } else {
        // FROSTED: a near-opaque tint, baked grain and a rim. No blur call at all, so old devices
        // never pay for a RenderEffect they cannot use.
        Modifier.background(resolved.tint.copy(alpha = resolved.tintAlpha))
    }

    val start = resolved.sheenStart
    val end = resolved.sheenEnd
    val sheen = if (start != null && end != null) {
        Modifier.background(Brush.linearGradient(listOf(start, end)))
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            // A floating surface casts the board's soft shadow; drawn before the clip so it falls outside the shape.
            .shadow(elevation = 18.dp, shape = shape, ambientColor = resolved.shadow, spotColor = resolved.shadow)
            .clip(shape)
            .then(blurModifier)
            .then(sheen)
            .border(width = borderWidth, color = resolved.rim, shape = shape)
            // The inset highlight along the top edge (`inset 0 1px 0 var(--rimtop)`): light catching the rim.
            .drawWithContent {
                drawContent()
                val inset = minOf(size.height, size.width) / 2f
                drawLine(
                    color = resolved.rimTop,
                    start = Offset(inset, 1.dp.toPx()),
                    end = Offset(size.width - inset, 1.dp.toPx()),
                    strokeWidth = 1.dp.toPx(),
                )
            },
        content = content,
    )
}

/** The resolved tier, for a screen that must decide how many surfaces to draw (max 3–4). */
@Composable
fun glassTier(spec: OsThemeSpec = OsTheme.spec): GlassTier = spec.glass.tier

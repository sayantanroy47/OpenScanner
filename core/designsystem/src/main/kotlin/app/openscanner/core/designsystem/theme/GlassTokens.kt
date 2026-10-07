// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The three glass tiers (ADR-0011, FR-UX-018).
 *
 * FULL blurs with a progressive edge and a light rim; REDUCED blurs uniformly; FROSTED does not blur
 * at all and uses a near-opaque tint, a baked grain and a rim, so it still reads as glass.
 */
enum class GlassTier {
    FULL,
    REDUCED,
    FROSTED,
    ;

    val blurs: Boolean get() = this != FROSTED

    companion object {
        fun fromId(id: String): GlassTier = when (id) {
            "full" -> FULL
            "reduced" -> REDUCED
            else -> FROSTED
        }

        val ids: List<String> get() = listOf("full", "reduced", "frosted")
    }
}

/**
 * Per-tier glass appearance. Values follow the design board's engineering spec: blur 22 dp with a
 * progressive edge, saturation 1.5 and a light rim for FULL; a uniform blur for REDUCED; a 95 % tint
 * with baked grain for FROSTED.
 */
data class GlassTokens(
    val tier: GlassTier,
    val blurRadius: Dp = 0.dp,
    val tintAlpha: Float = 0.12f,
    val tint: Color,
    val rim: Color,
    val rimWidth: Dp = 1.dp,
    val saturation: Float = 1f,
    /** Baked, tileable grain drawn over the tint; 0 disables it. */
    val grainAlpha: Float = 0f,
    /** FULL keeps a progressively stronger blur towards the edges. */
    val progressive: Boolean = false,
) {
    /** True when this tier blurs. FROSTED is a tint, a rim and baked grain, with no blur pass. */
    val blurs: Boolean get() = tier.blurs

    companion object {
        fun forTier(tier: GlassTier, colors: ColorTokens, dark: Boolean): GlassTokens = when (tier) {
            GlassTier.FULL -> GlassTokens(
                tier = tier,
                blurRadius = 22.dp,
                tintAlpha = if (dark) 0.20f else 0.28f,
                tint = if (dark) Color(0xFF241F17) else Color(0xFFFFFFFF),
                rim = colors.rim,
                saturation = 1.5f,
                progressive = true,
            )

            GlassTier.REDUCED -> GlassTokens(
                tier = tier,
                blurRadius = 14.dp,
                tintAlpha = if (dark) 0.26f else 0.34f,
                tint = if (dark) Color(0xFF241F17) else Color(0xFFFFFFFF),
                rim = colors.rim,
                saturation = 1.2f,
            )

            GlassTier.FROSTED -> GlassTokens(
                tier = tier,
                blurRadius = 0.dp,
                tintAlpha = 0.95f,
                tint = if (dark) Color(0xFF1D1A15) else Color(0xFFF6F2EA),
                rim = colors.rim,
                saturation = 1f,
                grainAlpha = if (dark) 0.05f else 0.035f,
            )
        }
    }
}

/**
 * The paper surface: one pre-baked, tileable texture per theme, drawn once on its own layer
 * (`drawWithCache`). It never animates (ARD §6).
 */
data class PaperTokens(
    val textureAsset: String? = null,
    val textureAlpha: Float = 0.03f,
    /** Warm cast applied to the paper colour so the scan reads as physical stock. */
    val warmTint: Color? = null,
)

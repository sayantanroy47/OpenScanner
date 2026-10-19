// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.theme

import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.R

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
    /**
     * The board's glass is a diagonal white sheen over the blur (`--glass`, 140deg), not a flat tint: strongest at
     * the top-left, fading toward the bottom-right. Null on the frosted tier, which is a flat fill.
     */
    val sheenStart: Color? = null,
    val sheenEnd: Color? = null,
    /** The brighter top edge of the rim (`--rimtop`), drawn as an inset highlight. */
    val rimTop: Color = rim,
    /** The drop shadow under a floating surface (`--gshadow`). */
    val shadow: Color = Color.Black.copy(alpha = 0.4f),
) {
    /** True when this tier blurs. FROSTED is a tint, a rim and baked grain, with no blur pass. */
    val blurs: Boolean get() = tier.blurs

    companion object {
        private fun rimFor(dark: Boolean) = Color.White.copy(alpha = if (dark) 0.11f else 0.95f)

        private fun rimTopFor(dark: Boolean) = if (dark) Color.White.copy(alpha = 0.16f) else Color.White

        private fun shadowFor(dark: Boolean) =
            if (dark) Color.Black.copy(alpha = 0.4f) else Color(0xFF46371E).copy(alpha = 0.15f)

        fun forTier(tier: GlassTier, colors: ColorTokens, dark: Boolean): GlassTokens = when (tier) {
            // Values are the board's (`gen.js` CSS): blur 22px saturate 150% (reduced: 10px, 120%), the white sheen
            // 12%→3.5% in dark and 82%→38% in light, rim 11%/95% white, a brighter top rim, and the shadow.
            GlassTier.FULL -> GlassTokens(
                tier = tier,
                blurRadius = 22.dp,
                tintAlpha = 0f,
                tint = Color.White,
                rim = rimFor(dark),
                saturation = 1.5f,
                progressive = true,
                sheenStart = Color.White.copy(alpha = if (dark) 0.12f else 0.82f),
                sheenEnd = Color.White.copy(alpha = if (dark) 0.035f else 0.38f),
                rimTop = rimTopFor(dark),
                shadow = shadowFor(dark),
            )

            GlassTier.REDUCED -> GlassTokens(
                tier = tier,
                blurRadius = 10.dp,
                tintAlpha = 0f,
                tint = Color.White,
                rim = rimFor(dark),
                saturation = 1.2f,
                sheenStart = Color.White.copy(alpha = if (dark) 0.12f else 0.82f),
                sheenEnd = Color.White.copy(alpha = if (dark) 0.035f else 0.38f),
                rimTop = rimTopFor(dark),
                shadow = shadowFor(dark),
            )

            GlassTier.FROSTED -> GlassTokens(
                tier = tier,
                blurRadius = 0.dp,
                tintAlpha = if (dark) 0.95f else 0.96f,
                tint = if (dark) Color(0xFF282420) else Color(0xFFFCFAF6),
                rim = rimFor(dark),
                saturation = 1f,
                grainAlpha = if (dark) 0.05f else 0.035f,
                rimTop = rimTopFor(dark),
                shadow = shadowFor(dark),
            )
        }
    }
}

/**
 * The paper surface: one pre-baked, tileable texture per theme, drawn once on its own layer
 * (`drawWithCache`). It never animates (ARD §6).
 *
 * ## The tiles are opaque, and that is this token's whole lesson
 *
 * [textureRes] points at an **opaque** tile that already *is* the paper — warm graphite between `#131110`
 * and `#1A1817`, warm off-white between `#ECE7DC` and `#F6F2EA`. The first version put the grain in the
 * tile's **alpha channel** over a flat tint, on the theory that the theme would tint it; the mean alpha came
 * out at 12/255, and drawing that at 5 % opacity composites about **0.2 %** of anything. It measured well and
 * rendered as nothing, which is the worst pair of properties an asset can have.
 *
 * So [textureAlpha] is **1**, and a theme changes its paper by *choosing a different tile* rather than by
 * changing an opacity — which is also what lets the frosted tier keep the texture (ADR-0011) with no
 * per-tier multiplier.
 *
 * ## The files
 *
 * `res/drawable-nodpi/os_core_designsystem_paper_{dark,light}.webp`, 256×256 lossless WebP, 6 KB and 29 KB.
 * The names carry the module's `resourcePrefix`, which lint's `ResourceName` rule requires of every resource
 * in a library module — the prefix is what stops two modules' `paper_dark` from colliding in the merged APK.
 * Generated by
 * `tools/design/paper-textures/generate_textures.py`, whose noise lattice wraps so the tile is **seamless by
 * construction** — a blur at the edge would have broken exactly that. `-nodpi` because a grain is not a
 * size: the density qualifier would rescale a texture whose whole point is that one pixel is one pixel.
 */
data class PaperTokens(
    /** The tileable paper, or null for a flat surface. */
    @param:DrawableRes val textureRes: Int? = null,
    /**
     * How strongly the tile is drawn.
     *
     * **1 by default**, because the tiles are opaque paper and not a translucent overlay; see this class's
     * KDoc. A theme that wanted quieter grain would ship a quieter tile rather than lower this — a value
     * below 1 multiplies against the tile's own contrast, which is how the grain disappeared the first time.
     */
    val textureAlpha: Float = 1f,
    /** Warm cast applied over the tile, or null to use the tile's own tint. */
    val warmTint: Color? = null,
    /**
     * Red, green and blue multipliers for the tile, or null for the tile as it is.
     *
     * How a second family gets its own paper from the same two tiles (idea board 29): a multiply keeps the grain,
     * where [warmTint]'s tint would flatten it to one colour.
     */
    val channelScale: FloatArray? = null,
    /**
     * The desk lamp (idea board 27): a very faint warm light falling from the top left, as if a lamp sat over the
     * desk. It is drawn once with the paper and never moves. 0 turns it off.
     */
    val lampAlpha: Float = 0f,
    /** The lamp's colour: a warm incandescent white. */
    val lampColor: Color = Color(0xFFFFC27A),
) {
    // `channelScale` is an array, so equality has to look inside it or every recomposition would see a new theme.
    override fun equals(other: Any?): Boolean = other is PaperTokens &&
        textureRes == other.textureRes &&
        textureAlpha == other.textureAlpha &&
        warmTint == other.warmTint &&
        channelScale.contentEquals(other.channelScale) &&
        lampAlpha == other.lampAlpha &&
        lampColor == other.lampColor

    override fun hashCode(): Int {
        var result = textureRes ?: 0
        result = 31 * result + textureAlpha.hashCode()
        result = 31 * result + (warmTint?.hashCode() ?: 0)
        result = 31 * result + (channelScale?.contentHashCode() ?: 0)
        result = 31 * result + lampAlpha.hashCode()
        result = 31 * result + lampColor.hashCode()
        return result
    }

    companion object {
        /** The light variant: warm off-white stock, with the lamp a shade stronger to read on a light page. */
        fun light() = PaperTokens(textureRes = R.drawable.os_core_designsystem_paper_light, lampAlpha = 0.09f)

        /** The dark variant: warm graphite under a faint lamp. */
        fun dark() = PaperTokens(textureRes = R.drawable.os_core_designsystem_paper_dark, lampAlpha = 0.085f)
    }
}

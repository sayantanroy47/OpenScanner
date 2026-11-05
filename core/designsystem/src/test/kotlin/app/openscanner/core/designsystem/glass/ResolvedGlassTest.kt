// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.designsystem.glass

import androidx.compose.ui.graphics.Color
import app.openscanner.core.designsystem.theme.GlassTier
import app.openscanner.core.designsystem.theme.GlassTokens
import org.junit.Test
import kotlin.test.assertEquals

/**
 * What a glass surface is drawn with: the tier's tokens, with the tint replaced when a colour is given and its opacity raised
 * to a floor when the surface must read as nearly solid (the viewer's bars over text, DF1-009).
 */
class ResolvedGlassTest {
    private val thin = GlassTokens(tier = GlassTier.FULL, tintAlpha = 0.12f, tint = Color.White, rim = Color.Black)
    private val paperish = GlassTokens(tier = GlassTier.FROSTED, tintAlpha = 0.96f, tint = Color.White, rim = Color.Black)

    @Test
    fun `without a floor the tier's own tint alpha and colour are kept`() {
        val resolved = resolvedGlass(thin, colorOverride = null, minTintAlpha = null)

        assertEquals(0.12f, resolved.tintAlpha)
        assertEquals(Color.White, resolved.tint)
    }

    @Test
    fun `a floor raises a thin tint to the floor`() {
        assertEquals(0.92f, resolvedGlass(thin, colorOverride = null, minTintAlpha = 0.92f).tintAlpha)
    }

    @Test
    fun `a floor never lowers a tint that is already more opaque`() {
        assertEquals(0.96f, resolvedGlass(paperish, colorOverride = null, minTintAlpha = 0.92f).tintAlpha)
    }

    @Test
    fun `the colour override replaces the tint, and the floor still applies`() {
        val resolved = resolvedGlass(thin, colorOverride = Color.Red, minTintAlpha = 0.92f)

        assertEquals(Color.Red, resolved.tint)
        assertEquals(0.92f, resolved.tintAlpha)
    }

    @Test
    fun `the rest of the tokens are the tier's, whatever the floor`() {
        val resolved = resolvedGlass(thin, colorOverride = Color.Red, minTintAlpha = 0.92f)

        assertEquals(thin.tier, resolved.tier)
        assertEquals(thin.rim, resolved.rim)
    }
}

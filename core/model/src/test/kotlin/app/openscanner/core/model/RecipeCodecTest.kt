// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The recipe is the non-destructive edit model (ADR-0004), so two properties matter more than any
 * other: a round-trip must not change what the user sees, and an op this build does not understand
 * must survive the round-trip instead of being dropped (ADR-0014).
 */
class RecipeCodecTest {
    @Test
    fun `a pristine recipe round-trips and hashes stably`() {
        val recipe = Recipe()

        val encoded = RecipeCodec.encode(recipe)
        val decoded = RecipeCodec.decode(encoded)

        assertThat(decoded.quad).isNull()
        assertThat(decoded.rotation).isEqualTo(0)
        assertThat(decoded.contentHash()).isEqualTo(recipe.contentHash())
        assertThat(recipe.isPristine).isTrue()
    }

    @Test
    fun `a full recipe round-trips field by field`() {
        val recipe = Recipe(
            quad = Quad(
                topLeft = Point(0.03f, 0.04f),
                topRight = Point(0.96f, 0.03f),
                bottomRight = Point(0.97f, 0.95f),
                bottomLeft = Point(0.02f, 0.96f),
            ),
            rotation = 90,
            pageSize = PageSize(preset = PaperPreset.A4, fit = PageFit.CONTAIN, marginMm = 4f),
            filter = FilterRef(id = FilterIds.MAGIC_COLOR, strength = 0.8f),
            adjust = Adjustments(brightness = 0.05f, contrast = 0.1f, detail = 0.2f),
            ops = listOf(RecipeOp(op = "shadow_removal")),
        )

        val decoded = RecipeCodec.decode(RecipeCodec.encode(recipe))

        assertThat(decoded.rotation).isEqualTo(90)
        assertThat(decoded.quad?.topLeft?.x).isWithin(1e-6f).of(0.03f)
        assertThat(decoded.pageSize.preset).isEqualTo(PaperPreset.A4)
        assertThat(decoded.pageSize.marginMm).isWithin(1e-6f).of(4f)
        assertThat(decoded.filter.id).isEqualTo(FilterIds.MAGIC_COLOR)
        assertThat(decoded.adjust.detail).isWithin(1e-6f).of(0.2f)
        assertThat(decoded.ops.map { it.op }).containsExactly("shadow_removal")
    }

    @Test
    fun `an op with a type this build does not implement is preserved verbatim`() {
        // A newer version may write an op name this build has never heard of. The op type is
        // deliberately open (a string discriminator plus a parameter map), so such an op decodes as
        // a RecipeOp and is re-encoded unchanged. Losing it would silently discard the user's edit
        // (ADR-0014).
        val fromNewerVersion = """
            {
              "recipeVersion": 1,
              "rotation": 0,
              "ops": [{"op": "dewarp", "version": 3, "parameters": {"amount": "0.5"}}]
            }
        """.trimIndent()

        val decoded = RecipeCodec.decode(fromNewerVersion)

        assertThat(decoded.ops.map { it.op }).containsExactly("dewarp")
        assertThat(decoded.ops.single().version).isEqualTo(3)
        assertThat(decoded.ops.single().parameters).containsEntry("amount", "0.5")
        assertThat(decoded.isPristine).isFalse()

        val reEncoded = RecipeCodec.encode(decoded)
        assertThat(reEncoded).contains("dewarp")
        assertThat(RecipeCodec.decode(reEncoded).ops.single().parameters).containsEntry("amount", "0.5")
    }

    @Test
    fun `an unreadable recipe falls back to the original rather than failing`() {
        assertThat(RecipeCodec.decode("not json").isPristine).isTrue()
        assertThat(RecipeCodec.decode(null).isPristine).isTrue()
        assertThat(RecipeCodec.decode("").isPristine).isTrue()
    }

    @Test
    fun `the content hash changes when anything that affects rendering changes`() {
        val base = Recipe()
        assertThat(base.contentHash()).isNotEqualTo(base.copy(rotation = 90).contentHash())
        assertThat(base.contentHash()).isNotEqualTo(base.copy(filter = FilterRef("bw")).contentHash())
        assertThat(base.contentHash())
            .isNotEqualTo(base.copy(adjust = Adjustments(contrast = 0.1f)).contentHash())
        assertThat(base.contentHash()).isEqualTo(Recipe().contentHash())
    }

    @Test
    fun `a custom paper size survives the codec and names a sheet`() {
        val recipe = Recipe(
            pageSize = PageSize(preset = PaperPreset.CUSTOM, customWidthMm = 100f, customHeightMm = 150f),
        )

        val decoded = RecipeCodec.decode(RecipeCodec.encode(recipe))

        assertThat(decoded.pageSize.preset).isEqualTo(PaperPreset.CUSTOM)
        assertThat(decoded.pageSize.widthMm).isEqualTo(100f)
        assertThat(decoded.pageSize.heightMm).isEqualTo(150f)
        assertThat(decoded.pageSize.hasSheet).isTrue()
        // A custom size with a zero side is not a sheet, so it composes like Auto instead of dividing by zero.
        assertThat(PageSize(preset = PaperPreset.CUSTOM, customWidthMm = 100f).hasSheet).isFalse()
        assertThat(PageSize().hasSheet).isFalse()
    }

    @Test
    fun `a recipe written before custom sizes existed still decodes with the capture quad empty`() {
        val old = """{"recipeVersion":1,"rotation":90}"""
        val decoded = RecipeCodec.decode(old)
        assertThat(decoded.rotation).isEqualTo(90)
        assertThat(decoded.capturedQuad).isNull()
        assertThat(decoded.pageSize.isDefault).isTrue()
    }

    @Test
    fun `a recipe at its captured crop and nothing else is still pristine`() {
        val quad = Quad(Point(0.1f, 0.1f), Point(0.9f, 0.1f), Point(0.9f, 0.9f), Point(0.1f, 0.9f))
        assertThat(Recipe(quad = quad, capturedQuad = quad).isPristine).isTrue()
        assertThat(Recipe(quad = Quad.FULL, capturedQuad = quad).isPristine).isFalse()
    }
}

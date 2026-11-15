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

    @Test
    fun `the blur op is stored under its stable id`() {
        assertThat(RecipeOpIds.BLUR).isEqualTo("blur")
        assertThat(RecipeCodec.encode(Recipe(ops = listOf(RecipeOp(RecipeOpIds.BLUR))))).contains("\"op\":\"blur\"")
    }

    @Test
    fun `a blur op keeps its mode, strength and strokes through the codec`() {
        val paths = "30:200,300 600,340;12:100,100"
        val recipe = Recipe(
            ops = listOf(
                RecipeOp(RecipeOpIds.BLUR, 1, mapOf("mode" to "blur", "strength" to "0.75", "paths" to paths)),
            ),
        )

        val decoded = RecipeCodec.decode(RecipeCodec.encode(recipe))

        val blur = decoded.ops.single()
        assertThat(blur.op).isEqualTo(RecipeOpIds.BLUR)
        assertThat(blur.version).isEqualTo(1)
        assertThat(blur.parameters).containsEntry("mode", "blur")
        assertThat(blur.parameters).containsEntry("strength", "0.75")
        assertThat(blur.parameters).containsEntry("paths", paths)
        assertThat(decoded.unknownOps).isEmpty()
    }

    @Test
    fun `a blur op with no parameters round-trips as an empty op`() {
        val recipe = Recipe(ops = listOf(RecipeOp(RecipeOpIds.BLUR)))

        val decoded = RecipeCodec.decode(RecipeCodec.encode(recipe))

        assertThat(decoded.ops.single()).isEqualTo(RecipeOp(RecipeOpIds.BLUR))
        assertThat(decoded.isPristine).isFalse()
    }

    @Test
    fun `a recipe written before the blur brush existed decodes with no blur and keeps its eraser strokes`() {
        val old = """{"recipeVersion":1,"rotation":0,"ops":[{"op":"inpaint","version":1,"parameters":{"paths":"20:100,100"}}]}"""

        val decoded = RecipeCodec.decode(old)

        assertThat(decoded.ops.map { it.op }).containsExactly(RecipeOpIds.INPAINT)
        assertThat(decoded.ops.none { it.op == RecipeOpIds.BLUR }).isTrue()
        assertThat(decoded.unknownOps).isEmpty()
        assertThat(decoded.ops.single().parameters).containsEntry("paths", "20:100,100")
    }

    @Test
    fun `a blur strength written as a number reads as the text it spells`() {
        val numeric = """{"recipeVersion":1,"ops":[{"op":"blur","version":1,"parameters":{"strength":0.75,"mode":"blur"}}]}"""

        val blur = RecipeCodec.decode(numeric).ops.single()

        assertThat(blur.parameters).containsEntry("strength", "0.75")
        assertThat(blur.parameters).containsEntry("mode", "blur")
    }

    @Test
    fun `a blur op written by a newer version keeps its version and parameters`() {
        val newer = """{"recipeVersion":1,"ops":[{"op":"blur","version":2,"parameters":{"mode":"pixelate","radius":"9"}}]}"""

        val decoded = RecipeCodec.decode(newer)
        val again = RecipeCodec.decode(RecipeCodec.encode(decoded))

        assertThat(decoded.ops.single().version).isEqualTo(2)
        assertThat(again.ops.single().version).isEqualTo(2)
        assertThat(again.ops.single().parameters).containsEntry("radius", "9")
        assertThat(again.unknownOps).isEmpty()
    }

    @Test
    fun `a blur and an eraser on one page are both kept, in order`() {
        val recipe = Recipe(
            ops = listOf(
                RecipeOp(RecipeOpIds.INPAINT, 1, mapOf("paths" to "20:100,100")),
                RecipeOp(RecipeOpIds.BLUR, 1, mapOf("mode" to "blur")),
            ),
        )

        val decoded = RecipeCodec.decode(RecipeCodec.encode(recipe))

        assertThat(decoded.ops.map { it.op }).containsExactly(RecipeOpIds.INPAINT, RecipeOpIds.BLUR).inOrder()
    }

    @Test
    fun `the content hash changes when a blur is added, moved or made stronger`() {
        val base = Recipe()
        val blur = RecipeOp(RecipeOpIds.BLUR, 1, mapOf("mode" to "pixelate", "strength" to "0.5", "paths" to "20:100,100"))
        val added = base.copy(ops = listOf(blur))
        val stronger = added.copy(ops = listOf(blur.copy(parameters = blur.parameters + ("strength" to "1"))))
        val blurred = added.copy(ops = listOf(blur.copy(parameters = blur.parameters + ("mode" to "blur"))))

        assertThat(added.contentHash()).isNotEqualTo(base.contentHash())
        assertThat(stronger.contentHash()).isNotEqualTo(added.contentHash())
        assertThat(blurred.contentHash()).isNotEqualTo(added.contentHash())
        assertThat(added.copy().contentHash()).isEqualTo(added.contentHash())
    }

    @Test
    fun `text this build cannot read is unreadable to a write, though it still shows as an empty recipe`() {
        // A write that read this as empty would store the empty recipe over the newer build's edits. decode keeps the
        // page showing; decodeOrNull is what lets the write refuse.
        assertThat(RecipeCodec.decodeOrNull("not json")).isNull()
        assertThat(RecipeCodec.decodeOrNull("[1, 2]")).isNull()
        assertThat(RecipeCodec.decodeOrNull(null)?.isPristine).isTrue()
        assertThat(RecipeCodec.decode("not json").isPristine).isTrue()
    }

    @Test
    fun `operations a newer build wrote keep their places when this build adds one and writes the recipe back`() {
        // A version this build cannot read makes the stored operations unreadable as typed ones, so all are kept as they were.
        val stored = """{"ops":[{"op":"erase","version":"two"},{"op":"dewarp","version":1}]}"""
        val decoded = RecipeCodec.decode(stored)
        assertThat(decoded.unknownOps).hasSize(2)

        val edited = decoded.copy(ops = listOf(RecipeOp(op = "crop")))
        val written = RecipeCodec.json.parseToJsonElement(RecipeCodec.encode(edited)) as kotlinx.serialization.json.JsonObject
        val names = (written["ops"] as kotlinx.serialization.json.JsonArray).map {
            (it as kotlinx.serialization.json.JsonObject)["op"].toString().trim('"')
        }
        // The two older operations stay first, in their order; the new one follows them. No place marker is written.
        assertThat(names).containsExactly("erase", "dewarp", "crop").inOrder()
        assertThat(RecipeCodec.encode(edited)).doesNotContain(RecipeCodec.POSITION_KEY)
        // The marker held in memory does not move the hash of what renders.
        assertThat(RecipeCodec.decode(RecipeCodec.encode(decoded)).contentHash()).isEqualTo(decoded.contentHash())
    }
}

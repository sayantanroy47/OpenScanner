// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ops

import app.openscanner.core.domain.imaging.RenderPipeline
import app.openscanner.core.domain.imaging.StepInput
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.Recipe
import app.openscanner.core.model.RecipeCodec
import app.openscanner.core.model.RecipeOp
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.nio.ByteBuffer

/** The recipe's operations: their schemas, their dispatch, their place in the render key, and the codec that carries them. */
class RecipeOpsTest {
    /** A codec that round-trips exactly: the "JPEG" is the picture's size followed by its bytes. */
    private object RawCodec : PixelCodec {
        override fun decode(jpeg: ByteArray): PixelImage? {
            if (jpeg.size < HEADER) return null
            val buffer = ByteBuffer.wrap(jpeg)
            val w = buffer.int
            val h = buffer.int
            return PixelImage(w, h, jpeg.copyOfRange(HEADER, jpeg.size))
        }

        override fun encode(image: PixelImage, quality: Int): ByteArray =
            ByteBuffer.allocate(HEADER + image.rgb.size).putInt(image.width).putInt(image.height).put(image.rgb).array()

        const val HEADER = 8
    }

    /** Makes every pixel [value] bigger, to see which operations ran, in what order and with which parameters. */
    private class Brighten(id: String, override val engineVersion: String = "b1", version: Int = 1) : RecipeOpHandler {
        override val schema = OpSchema(id, version, listOf(OpParam.IntParam("by", 10, 0, 100)))

        override fun apply(image: PixelImage, parameters: OpParameters, context: OpContext): PixelImage {
            val out = image.copy()
            val by = parameters.int("by")
            for (i in out.rgb.indices) out.rgb[i] = ((out.rgb[i].toInt() and 0xFF) + by).coerceAtMost(255).toByte()
            return out
        }
    }

    private val page = Page(
        id = PageId("p"), documentId = DocumentId("d"), index = 0, originalPath = "x",
        recipe = Recipe(), engineVersion = "e", renderPath = null, thumbPath = null, width = 2, height = 2,
    )

    private fun picture(value: Int) = RawCodec.encode(PixelImage.filled(2, 2, value, value, value), 90)

    /** [RawCodec] that counts what it is asked to do, to see that a render's picture is encoded once. */
    private class CountingCodec : PixelCodec {
        var decodes = 0
        var encodes = 0

        override fun decode(jpeg: ByteArray): PixelImage? {
            decodes++
            return RawCodec.decode(jpeg)
        }

        override fun encode(image: PixelImage, quality: Int): ByteArray? {
            encodes++
            return RawCodec.encode(image, quality)
        }
    }

    /** What the step made, read as the render would read it: the step hands on pixels, so they are encoded here, once. */
    private fun runStep(registry: OpRegistry, recipe: Recipe): Pair<PixelImage?, Map<String, String>> =
        kotlinx.coroutines.runBlocking {
            val step = RecipeOpStep(registry, RawCodec)
            val result = step.process(StepInput(picture(100), page, recipe)).getOrNull()!!
            RawCodec.decode(result.pixels.encode(ImageOps.RENDER_QUALITY)!!) to result.engines
        }

    // ---- schemas -----------------------------------------------------------------------------------------------------

    @Test
    fun a_parameter_that_is_missing_wrong_or_out_of_range_becomes_one_the_operation_can_use() {
        val schema = OpSchema(
            "t", 1,
            listOf(
                OpParam.FloatParam("f", 0.5f, 0f, 1f),
                OpParam.IntParam("i", 3, 1, 9),
                OpParam.BoolParam("b", true),
                OpParam.ChoiceParam("c", listOf("a", "b"), "a"),
            ),
        )

        val normal = schema.normalise(mapOf("f" to "7", "i" to "2.9", "b" to "no", "c" to "z", "extra" to "1"))

        assertThat(normal).containsExactly("f", "1.0", "i", "2", "b", "true", "c", "a")
        assertThat(schema.normalise(emptyMap())).containsExactly("f", "0.5", "i", "3", "b", "true", "c", "a")
        assertThat(schema.normalise(mapOf("f" to "NaN"))["f"]).isEqualTo("0.5")
    }

    @Test
    fun an_operation_names_each_parameter_once_and_a_default_that_is_a_choice() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            OpSchema("t", 1, listOf(OpParam.BoolParam("x", true), OpParam.BoolParam("x", false)))
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            OpParam.ChoiceParam("c", listOf("a"), "z")
        }
    }

    // ---- dispatch ----------------------------------------------------------------------------------------------------

    @Test
    fun the_operations_run_in_the_order_the_recipe_lists_them_with_their_parameters() {
        val registry = OpRegistry(listOf(Brighten("one"), Brighten("two")))
        val recipe =
            Recipe(ops = listOf(RecipeOp("one", 1, mapOf("by" to "5")), RecipeOp("two", 1, mapOf("by" to "20"))))

        val (image, engines) = runStep(registry, recipe)

        assertThat(image!!.red(0, 0)).isEqualTo(125)
        assertThat(engines).containsExactly("op:one", "b1", "op:two", "b1")
    }

    @Test
    fun an_operation_this_build_does_not_know_or_that_a_newer_version_wrote_is_skipped_and_the_rest_run() {
        val registry = OpRegistry(listOf(Brighten("known")))
        val recipe = Recipe(
            ops = listOf(
                RecipeOp("from_the_future", 1, mapOf("by" to "50")),
                RecipeOp("known", 7, mapOf("by" to "50")),
                RecipeOp("known", 1, mapOf("by" to "3")),
            ),
        )

        val (image, _) = runStep(registry, recipe)

        assertThat(image!!.red(0, 0)).isEqualTo(103)
    }

    @Test
    fun an_operation_that_throws_is_skipped_and_the_render_carries_on() {
        val broken = object : RecipeOpHandler {
            override val schema = OpSchema("broken", 1, emptyList())
            override val engineVersion = "x"
            override fun apply(image: PixelImage, parameters: OpParameters, context: OpContext): PixelImage =
                error("this operation is broken")
        }
        val registry = OpRegistry(listOf(broken, Brighten("ok")))

        val (image, engines) = runStep(registry, Recipe(ops = listOf(RecipeOp("broken", 1), RecipeOp("ok", 1))))

        assertThat(image!!.red(0, 0)).isEqualTo(110)
        assertThat(engines.keys).containsExactly("op:ok")
    }

    @Test
    fun with_nothing_to_run_the_picture_is_not_touched() = runTest {
        val step = RecipeOpStep(OpRegistry(listOf(Brighten("ok"))), RawCodec)
        val original = byteArrayOf(1, 2, 3)

        val recipe = Recipe(ops = listOf(RecipeOp("elsewhere", 1)))
        val result = step.process(StepInput(original, page, recipe)).getOrNull()!!

        assertThat(result.jpeg).isSameInstanceAs(original)
    }

    @Test
    fun a_page_with_operations_is_encoded_once_by_the_render_not_by_the_operations() = runTest {
        val codec = CountingCodec()
        val recipe = Recipe(ops = listOf(RecipeOp("one", 1, mapOf("by" to "5"))))
        val pipeline = RenderPipeline(listOf(RecipeOpStep(OpRegistry(listOf(Brighten("one"))), codec)))

        val output = pipeline.run(StepInput(picture(100), page, recipe))

        // The picture is decoded once from the page's bytes and encoded once, at the end: one lossy generation, as for any page.
        assertThat(codec.decodes).isEqualTo(1)
        assertThat(codec.encodes).isEqualTo(1)
        assertThat(output.failedSteps).isEmpty()
        assertThat(RawCodec.decode(output.jpeg)!!.red(0, 0)).isEqualTo(105)
    }

    @Test
    fun a_step_with_nothing_to_run_hands_the_picture_on_without_decoding_or_encoding_it() = runTest {
        val codec = CountingCodec()
        val step = RecipeOpStep(OpRegistry(listOf(Brighten("ok"))), codec)
        val input = StepInput(picture(100), page, Recipe(ops = listOf(RecipeOp("elsewhere", 1))))

        val result = step.process(input).getOrNull()!!

        assertThat(result.pixels).isSameInstanceAs(input.pixels)
        assertThat(codec.decodes).isEqualTo(0)
        assertThat(codec.encodes).isEqualTo(0)
    }

    @Test
    fun two_operations_may_not_share_an_id() {
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            OpRegistry(listOf(Brighten("same"), Brighten("same")))
        }
    }

    // ---- the render key ----------------------------------------------------------------------------------------------

    @Test
    fun the_versions_of_the_operations_a_recipe_uses_are_part_of_what_a_render_is_keyed_on() {
        val old =
            RenderPipeline(listOf(RecipeOpStep(OpRegistry(listOf(Brighten("ok", engineVersion = "v1"))), RawCodec)))
        val improved =
            RenderPipeline(listOf(RecipeOpStep(OpRegistry(listOf(Brighten("ok", engineVersion = "v2"))), RawCodec)))
        val uses = Recipe(ops = listOf(RecipeOp("ok", 1)))
        val doesNot = Recipe()

        assertThat(old.opVersions(uses)).isNotEqualTo(improved.opVersions(uses))
        // A page that does not use the operation is not re-rendered when it improves.
        assertThat(old.opVersions(doesNot)).isEqualTo(improved.opVersions(doesNot))
        assertThat(old.opVersions(doesNot)).isEmpty()
    }

    // ---- the blur brush's stage (FR-EDT-018) --------------------------------------------------------------------------

    @Test
    fun the_blur_brush_runs_in_the_late_step_only_and_its_version_is_part_of_the_render_key() = runTest {
        val registry = OpRegistry(listOf(BlurOp()))
        val stroke = BrushStroke(200, listOf(500 to 500))
        val recipe = Recipe(ops = listOf(BlurOp.SCHEMA.op(mapOf(BlurOp.PATHS to BrushPaths.encode(listOf(stroke))))))
        val early = RecipeOpStep(registry, RawCodec)
        val late = RecipeOpStep(registry, RawCodec, stage = OpStage.LATE)

        val earlyResult = early.process(StepInput(picture(100), page, recipe)).getOrNull()!!
        val lateResult = late.process(StepInput(picture(100), page, recipe)).getOrNull()!!

        assertThat(earlyResult.engines).isEmpty()
        assertThat(lateResult.engines).containsExactly("op:blur", BlurOp().engineVersion)
        assertThat(early.versionsFor(recipe)).isEmpty()
        assertThat(late.versionsFor(recipe)).containsExactly("op:blur", BlurOp().engineVersion)
    }

    // ---- the codec ---------------------------------------------------------------------------------------------------

    @Test
    fun a_parameter_written_as_a_number_or_a_flag_does_not_cost_the_page_its_recipe() {
        val json = """
            {"recipeVersion":1,"rotation":90,"straighten":1.5,
             "ops":[{"op":"dewarp","version":1,"parameters":{"top":0.05,"auto":true,"mode":"manual"}}]}
        """.trimIndent()

        val recipe = RecipeCodec.decode(json)

        assertThat(recipe.rotation).isEqualTo(90)
        assertThat(recipe.straighten).isEqualTo(1.5f)
        assertThat(recipe.ops.single().parameters).containsExactly("top", "0.05", "auto", "true", "mode", "manual")
    }

    @Test
    fun a_recipe_that_still_cannot_be_read_keeps_what_can_and_sets_its_operations_aside() {
        // The turn is fine; the operations are of a shape this build has never seen.
        val json = """{"rotation":270,"ops":[{"op":"x","version":"two","parameters":7}]}"""

        val recipe = RecipeCodec.decode(json)

        assertThat(recipe.rotation).isEqualTo(270)
        assertThat(recipe.ops).isEmpty()
        assertThat(recipe.unknownOps).hasSize(1)
    }

    @Test
    fun an_operation_survives_a_round_trip_through_the_codec_with_its_text_parameters() {
        val recipe = Recipe(ops = listOf(DewarpOp.SCHEMA.op(mapOf("mode" to "manual", "top" to "0.04"))))

        val again = RecipeCodec.decode(RecipeCodec.encode(recipe))

        assertThat(again.ops).isEqualTo(recipe.ops)
        assertThat(again.ops.single().parameters["top"]).isEqualTo("0.04")
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.imaging

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.domain.ops.OpRegistry
import app.openscanner.core.domain.ops.RecipeOpStep
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.model.PageSize
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.core.model.Recipe
import app.openscanner.core.testing.FakeImageOps
import app.openscanner.engine.imaging.HANDOFF_QUALITY
import app.openscanner.engine.imaging.ImageOps
import app.openscanner.engine.imaging.PagePixels
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * A render is decoded once and encoded once (A2-D05): the steps hand pixels to each other, [EncodeStep] encodes at the end at
 * the quality asked for, and every picture made on the way is closed, on every path.
 */
class RenderPipelineTest {
    /** A picture that records what was asked of it. Its "JPEG" is its name, so a test can read which picture was encoded. */
    private class Picture(val name: String, private val log: MutableList<String>) : PagePixels {
        override val widthPx: Int = 10
        override val heightPx: Int = 20
        val encodes = mutableListOf<Int>()
        var closes = 0

        override fun encode(quality: Int): ByteArray? {
            encodes += quality
            log += "encode $name"
            return if (name == UNENCODABLE) null else name.encodeToByteArray()
        }

        override fun close() {
            closes++
            log += "close $name"
        }
    }

    private val log = mutableListOf<String>()
    private val made = LinkedHashMap<String, Picture>()

    /** A pixel step: a new picture named [name], made from whatever it was given. */
    private fun making(name: String) = object : PipelineStep {
        override val id: String = name

        override suspend fun process(input: StepInput): OsResult<StepOutput> {
            log += "step $name"
            val picture = Picture(name, log).also { made[name] = it }
            return OsResult.success(StepOutput(picture, mapOf(name to "1")))
        }
    }

    /** A step with nothing to do: the picture it was given goes on. */
    private val passing = object : PipelineStep {
        override val id: String = "pass"

        override suspend fun process(input: StepInput): OsResult<StepOutput> {
            log += "step pass"
            return OsResult.success(StepOutput(input.pixels))
        }
    }

    /** A step that reads bytes, twice, and hands back one byte more (the recipe operations work this way). */
    private val bytewise = object : PipelineStep {
        override val id: String = "bytes"

        override suspend fun process(input: StepInput): OsResult<StepOutput> {
            log += "step bytes"
            val first = input.jpeg
            check(input.jpeg === first) { "the bytes are encoded once however often they are read" }
            return OsResult.success(StepOutput(first + byteArrayOf(1), 0, 0))
        }
    }

    private val page = Page(
        id = PageId("p"), documentId = DocumentId("d"), index = 0, originalPath = "x",
        recipe = Recipe(), engineVersion = "e", width = 4, height = 3,
    )
    private val original = byteArrayOf(9, 9, 9)

    private suspend fun RenderPipeline.render(quality: Int = ImageOps.RENDER_QUALITY) =
        run(StepInput(original, page, page.recipe), quality)

    @Test
    fun the_render_is_encoded_once_after_every_step_at_the_quality_asked_for() = runTest {
        val output = RenderPipeline(listOf(making("warp"), making("filter"), making("compose"))).render(quality = 80)

        assertThat(output.jpeg).isEqualTo("compose".encodeToByteArray())
        assertThat(made.getValue("warp").encodes).isEmpty()
        assertThat(made.getValue("filter").encodes).isEmpty()
        assertThat(made.getValue("compose").encodes).containsExactly(80)
        // Each picture is closed once the next one exists; the last one once it is encoded.
        assertThat(log).containsExactly(
            "step warp", "step filter", "close warp", "step compose", "close filter", "encode compose", "close compose",
        ).inOrder()
        assertThat(output.engines).containsExactly("warp", "1", "filter", "1", "compose", "1")
        assertThat(output.widthPx to output.heightPx).isEqualTo(10 to 20)
    }

    @Test
    fun a_step_with_nothing_to_do_hands_the_same_picture_on_without_closing_it() = runTest {
        RenderPipeline(listOf(passing, making("warp"), passing, passing)).render()

        val warp = made.getValue("warp")
        assertThat(warp.encodes).containsExactly(ImageOps.RENDER_QUALITY)
        assertThat(warp.closes).isEqualTo(1)
        assertThat(log.last()).isEqualTo("close warp")
    }

    @Test
    fun an_untouched_page_is_the_originals_own_bytes_and_nothing_is_encoded() = runTest {
        val output = RenderPipeline(listOf(passing, passing)).render()

        assertThat(output.jpeg).isSameInstanceAs(original)
        assertThat(log.none { it.startsWith("encode") }).isTrue()
    }

    @Test
    fun a_step_that_reads_bytes_gets_the_pixels_encoded_once_near_losslessly() = runTest {
        val output = RenderPipeline(listOf(making("warp"), bytewise)).render()

        val warp = made.getValue("warp")
        assertThat(warp.encodes).containsExactly(HANDOFF_QUALITY)
        assertThat(warp.closes).isEqualTo(1)
        // The byte step's output is already a JPEG: it is the render, not encoded again.
        assertThat(output.jpeg).isEqualTo("warp".encodeToByteArray() + byteArrayOf(1))
    }

    @Test
    fun a_recipe_operation_step_with_nothing_to_run_does_not_cost_an_encode() = runTest {
        val refusing = object : PixelCodec {
            override fun decode(jpeg: ByteArray): PixelImage = error("not decoded")

            override fun encode(image: PixelImage, quality: Int): ByteArray = error("not encoded")
        }

        RenderPipeline(listOf(making("warp"), RecipeOpStep(OpRegistry(emptyList()), refusing))).render()

        assertThat(made.getValue("warp").encodes).containsExactly(ImageOps.RENDER_QUALITY)
    }

    @Test
    fun a_failed_step_is_skipped_and_named() = runTest {
        val failing = object : PipelineStep {
            override val id: String = "broken"

            override suspend fun process(input: StepInput): OsResult<StepOutput> =
                OsResult.failure(OsError.Failed("broken"))
        }

        val output = RenderPipeline(listOf(making("warp"), failing)).render()

        assertThat(output.failedSteps).containsExactly("broken")
        assertThat(output.jpeg).isEqualTo("warp".encodeToByteArray())
    }

    @Test
    fun every_picture_is_closed_when_a_step_throws() = runTest {
        val throwing = object : PipelineStep {
            override val id: String = "throws"

            override suspend fun process(input: StepInput): OsResult<StepOutput> = throw IllegalStateException("boom")
        }
        val pipeline = RenderPipeline(listOf(making("warp"), throwing))
        val thrown = runCatching { pipeline.render() }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(IllegalStateException::class.java)

        assertThat(made.getValue("warp").closes).isEqualTo(1)
        assertThat(made.getValue("warp").encodes).isEmpty()
    }

    @Test
    fun a_picture_that_cannot_be_encoded_is_reported_as_the_encode_failing() = runTest {
        val output = RenderPipeline(listOf(making(UNENCODABLE))).render()

        assertThat(output.failedSteps).containsExactly(RenderPipeline.ENCODE_ID)
        assertThat(made.getValue(UNENCODABLE).closes).isEqualTo(1)
    }

    @Test
    fun the_render_steps_run_in_their_fixed_order_and_the_page_is_encoded_after_the_last() = runTest {
        val ops = FakeImageOps()
        val steps = RenderPipeline(listOf(WarpStep(ops), RotateStep(ops), FilterStep(ops), ComposeStep(ops)))
        val recipe = Recipe(
            quad = Quad(Point(0.1f, 0.1f), Point(0.9f, 0.1f), Point(0.9f, 0.9f), Point(0.1f, 0.9f)),
            rotation = 90,
            straighten = 2f,
            filter = FilterRef(FilterIds.MAGIC_COLOR),
            pageSize = PageSize(preset = PaperPreset.A4),
        )

        val output = steps.run(StepInput(original, page.copy(recipe = recipe), recipe), quality = 85)

        assertThat(ops.calls).containsExactly("warp", "rotate", "straighten", "filter:magic_color", "compose").inOrder()
        // The engine's byte operations each append one marker: warp 1, rotate 2, straighten 3, filter 4, compose 5.
        assertThat(output.jpeg).isEqualTo(original + byteArrayOf(1, 2, 3, 4, 5))
    }

    @Test
    fun a_turn_whose_tilt_has_nothing_to_do_keeps_the_turned_picture_open() = runTest {
        val turnedPicture = Picture("turned", log)
        val ops = object : ImageOps by FakeImageOps() {
            override suspend fun rotate(page: PagePixels, degrees: Int): PagePixels = turnedPicture

            override suspend fun straighten(page: PagePixels, degrees: Float): PagePixels = page
        }
        val recipe = Recipe(rotation = 90, straighten = 1f)

        val output = RotateStep(ops).process(StepInput(original, page.copy(recipe = recipe), recipe)).getOrNull()!!

        assertThat(output.pixels).isSameInstanceAs(turnedPicture)
        assertThat(turnedPicture.closes).isEqualTo(0)
    }

    @Test
    fun the_encode_quality_is_kept_between_1_and_100() {
        assertThat(EncodeStep(0).quality).isEqualTo(1)
        assertThat(EncodeStep(140).quality).isEqualTo(100)
        assertThat(EncodeStep().quality).isEqualTo(ImageOps.RENDER_QUALITY)
    }

    private companion object {
        const val UNENCODABLE = "unencodable"
    }
}

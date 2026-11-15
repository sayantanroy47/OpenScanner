// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.ocr

import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.imaging.PipelineStep
import app.openscanner.core.domain.imaging.RenderPipeline
import app.openscanner.core.domain.imaging.StepInput
import app.openscanner.core.domain.imaging.StepOutput
import app.openscanner.core.model.Adjustments
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.FilterRef
import app.openscanner.core.model.Ids
import app.openscanner.core.model.Page
import app.openscanner.core.model.Point
import app.openscanner.core.model.Quad
import app.openscanner.core.model.Recipe
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.ocr.OcrLine
import app.openscanner.engine.ocr.OcrOutcome
import app.openscanner.engine.ocr.OcrPageResult
import app.openscanner.engine.ocr.OcrRegion
import app.openscanner.engine.ocr.OcrRequest
import app.openscanner.engine.ocr.OcrWord
import app.openscanner.engine.ocr.RecognizerRegistry
import app.openscanner.engine.ocr.TextRecognizer
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * A page whose look is bilevel is read from its tone picture, with its boxes on the page as displayed (R4 OCRSRC); every other page
 * is read from its render, with no second picture drawn.
 *
 * The pipeline's one step stands in for the whole render: it records the recipe it was asked to draw and hands back a picture of
 * a size the test sets, so each test says which picture the reader got and what shape it had.
 */
class OcrReadingPictureTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val dispatchers = TestDispatchers(eager = true)
    private val store = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers, search = store.search)
    }

    /** The word's box on the picture the reader is given, as a fraction of it: the reader's boxes are page-relative. */
    private val box = listOf(Point(0.1f, 0.2f), Point(0.5f, 0.2f), Point(0.5f, 0.25f), Point(0.1f, 0.25f))

    private class Reader(private val box: List<Point>) : TextRecognizer {
        override val engine = "scripted"
        override val engineVersion = "1"
        override val isAvailable = true
        override val supportedLanguages = emptySet<String>()
        val read = mutableListOf<ByteArray>()
        val regions = mutableListOf<OcrRegion?>()

        override suspend fun recognize(request: OcrRequest): OcrOutcome {
            read += request.jpeg
            regions += request.region
            return OcrOutcome.Recognised(
                OcrPageResult(request.pageId, listOf(OcrLine(listOf(OcrWord("Total", box, 0.9f)))), "en", engine, engineVersion),
            )
        }
    }

    /** The render pipeline, reduced to one step that draws [toneSize] and remembers what it was asked for. */
    private class Drawing : PipelineStep {
        override val id = "draw"
        val recipes = mutableListOf<Recipe>()
        var toneSize = 1000 to 1400
        var fails = false

        override suspend fun process(input: StepInput): OsResult<StepOutput> {
            recipes += input.recipe
            if (fails) return OsResult.failure(OsError.Failed("warp_failed"))
            return OsResult.success(StepOutput(TONE, toneSize.first, toneSize.second))
        }
    }

    private val reader = Reader(box)
    private val drawing = Drawing()
    private val sizes = HashMap<String, Pair<Int, Int>>()
    private val job by lazy {
        OcrJob(
            RecognizerRegistry(listOf(reader)),
            temp.store,
            { OsResult.success(Unit) },
            dispatchers,
            readingPicture = ToneReadingPicture(RenderPipeline(listOf(drawing))) { path -> sizes[path] },
        )
    }

    /** A page with [recipe] whose render is a file of its own, [renderSize] in pixels. */
    private suspend fun page(recipe: Recipe, renderSize: Pair<Int, Int> = 1000 to 1400, autoChoice: String? = null): Page {
        val doc = repository.create(title = "Doc", isDraft = false)
        val id = Ids.page()
        val original = temp.store.originalFile(doc.id, id).apply {
            parentFile?.mkdirs()
            writeBytes(ORIGINAL)
        }
        repository.addPage(doc.id, original.absolutePath, "h", "capture", pageId = id, width = 10, height = 10)
        val render = File(original.parentFile, "render-${id.value}.jpg").apply { writeBytes(RENDER) }
        autoChoice?.let { OcrReadingLook.autoChoiceFile(render).writeText(it) }
        sizes[render.absolutePath] = renderSize
        return repository.page(id)!!.copy(recipe = recipe, renderPath = render.absolutePath)
    }

    private val crop = Quad(Point(0.1f, 0.05f), Point(0.9f, 0.1f), Point(0.95f, 0.9f), Point(0.05f, 0.95f))
    private val blackAndWhite = Recipe(
        quad = crop,
        rotation = 90,
        straighten = 1.5f,
        filter = FilterRef(FilterIds.BLACK_AND_WHITE),
        adjust = Adjustments(brightness = 0.2f),
    )

    @Test
    fun a_black_and_white_page_is_read_from_its_tone_picture_with_the_same_geometry() = runTest {
        val page = page(blackAndWhite)

        job.recognize(page)

        assertThat(reader.read.single()).isEqualTo(TONE)
        val drawn = drawing.recipes.single()
        // The look and its sliders are gone; the crop, the turn and the tilt are the render's own.
        assertThat(drawn.filter.id).isEqualTo(FilterIds.ORIGINAL)
        assertThat(drawn.adjust).isEqualTo(Adjustments())
        assertThat(drawn.quad).isEqualTo(crop)
        assertThat(drawn.rotation).isEqualTo(90)
        assertThat(drawn.straighten).isEqualTo(1.5f)
    }

    @Test
    fun the_boxes_read_on_the_tone_picture_are_on_the_page_as_displayed() = runTest {
        val page = page(blackAndWhite)

        val result = job.recognize(page).getOrNull()!!

        assertThat(result.words.single().corners).isEqualTo(box)
        assertThat(job.readRecorded(page)!!.words.single().corners).isEqualTo(box)
    }

    @Test
    fun a_tone_picture_at_another_scale_gives_the_same_boxes() = runTest {
        // The render is 2000 x 2800; the tone picture half that. Boxes are fractions of the page, so they come back unchanged.
        drawing.toneSize = 1000 to 1400
        val page = page(blackAndWhite, renderSize = 2000 to 2800)

        val result = job.recognize(page).getOrNull()!!

        assertThat(reader.read.single()).isEqualTo(TONE)
        assertThat(result.words.single().corners).isEqualTo(box)
    }

    @Test
    fun a_tone_picture_of_another_shape_is_not_read_and_the_render_is() = runTest {
        drawing.toneSize = 1400 to 1000
        val page = page(blackAndWhite, renderSize = 1000 to 1400)

        job.recognize(page)

        assertThat(reader.read.single()).isEqualTo(RENDER)
    }

    @Test
    fun a_tone_picture_that_lost_a_step_is_not_read_and_the_render_is() = runTest {
        drawing.fails = true
        val page = page(blackAndWhite)

        assertThat(job.recognize(page).isSuccess).isTrue()
        assertThat(reader.read.single()).isEqualTo(RENDER)
    }

    @Test
    fun a_page_whose_look_keeps_its_text_is_read_from_its_render_with_no_extra_picture() = runTest {
        for (look in listOf(FilterIds.MAGIC_COLOR, FilterIds.GRAYSCALE, FilterIds.ORIGINAL, FilterIds.RECEIPT)) {
            job.recognize(page(blackAndWhite.copy(filter = FilterRef(look))))
        }

        assertThat(reader.read.map { it.toList() }).containsExactlyElementsIn(List(4) { RENDER.toList() })
        assertThat(drawing.recipes).isEmpty()
    }

    @Test
    fun auto_is_read_from_the_tone_picture_only_when_it_chose_black_and_white() = runTest {
        val auto = blackAndWhite.copy(filter = FilterRef(FilterIds.AUTO))
        job.recognize(page(auto, autoChoice = FilterIds.BLACK_AND_WHITE))
        job.recognize(page(auto, autoChoice = FilterIds.MAGIC_COLOR))
        job.recognize(page(auto))

        assertThat(reader.read.map { it.toList() }).containsExactly(TONE.toList(), RENDER.toList(), RENDER.toList()).inOrder()
    }

    @Test
    fun a_one_bit_look_is_bilevel_whatever_its_filter() {
        assertThat(OcrReadingLook.destroysText(FilterRef(FilterIds.MAGIC_COLOR, oneBit = true), null)).isTrue()
        assertThat(OcrReadingLook.destroysText(FilterRef(FilterIds.BLACK_AND_WHITE), null)).isTrue()
        assertThat(OcrReadingLook.destroysText(FilterRef(FilterIds.WHITEBOARD), null)).isFalse()
    }

    @Test
    fun the_text_read_from_the_tone_picture_is_kept_against_the_render_and_not_read_again() = runTest {
        val page = page(blackAndWhite)

        job.recognize(page)
        job.recognize(page)

        assertThat(reader.read).hasSize(1)
    }

    @Test
    fun reading_a_region_again_reads_the_same_part_of_the_tone_picture() = runTest {
        val page = page(blackAndWhite)
        val region = OcrRegion(0.1f, 0.2f, 0.5f, 0.3f)

        job.readRegion(page, region)

        assertThat(reader.read.single()).isEqualTo(TONE)
        assertThat(reader.regions.single()).isEqualTo(region)
    }

    private companion object {
        val ORIGINAL = byteArrayOf(1, 2, 3)
        val RENDER = byteArrayOf(7, 7, 7)
        val TONE = byteArrayOf(5, 5, 5)
    }
}

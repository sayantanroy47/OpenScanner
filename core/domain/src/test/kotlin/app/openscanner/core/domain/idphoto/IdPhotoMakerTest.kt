// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.idphoto

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.domain.imaging.PipelineStep
import app.openscanner.core.domain.imaging.RenderPipeline
import app.openscanner.core.domain.imaging.StepInput
import app.openscanner.core.domain.imaging.StepOutput
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FilterIds
import app.openscanner.core.model.Ids
import app.openscanner.core.model.PageId
import app.openscanner.core.model.SourceMode
import app.openscanner.core.presets.IdPhotoPresets
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.engine.imaging.PixelCodec
import app.openscanner.engine.imaging.PixelImage
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import java.nio.ByteBuffer

/** The identity-photo job from a page to files and a document (M1 1.20-02), with the real repository over fake tables. */
class IdPhotoMakerTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers)
    }

    /** A codec whose bytes are the pixels, so the picture that goes in is exactly the picture that comes out. */
    private object RawCodec : PixelCodec {
        override fun decode(jpeg: ByteArray): PixelImage? {
            if (jpeg.size < 8) return null
            val buffer = ByteBuffer.wrap(jpeg)
            val w = buffer.int
            val h = buffer.int
            return runCatching { PixelImage(w, h, jpeg.copyOfRange(8, jpeg.size)) }.getOrNull()
        }

        override fun encode(image: PixelImage, quality: Int): ByteArray {
            // Smaller at lower quality, so the size search has something to search: every second pixel is dropped per
            // ten points of quality below 90, which is a made-up curve and only has to be monotonic.
            val keep = if (quality >= 90) image.rgb.size else image.rgb.size / 2
            val buffer = ByteBuffer.allocate(8 + keep).putInt(image.width).putInt(image.height)
            return buffer.put(image.rgb, 0, keep).array()
        }
    }

    /** The warp step does nothing here: the page's original is the picture. */
    private val identity = object : PipelineStep {
        override val id = "warp"

        override suspend fun process(input: StepInput): OsResult<StepOutput> {
            val image = RawCodec.decode(input.jpeg)!!
            return OsResult.success(StepOutput(input.jpeg, image.width, image.height))
        }
    }

    private val renderer by lazy { PageRenderer(temp.store, RenderPipeline(listOf(identity)), dispatchers) }
    private val maker by lazy {
        IdPhotoMaker(repository, renderer, RawCodec, IdPhotoExporter(RawCodec, dispatchers), temp.store, dispatchers)
    }

    private fun picture(): PixelImage {
        val image = PixelImage.filled(400, 500, 230, 232, 236)
        for (y in 100 until 300) for (x in 130 until 270) image.set(x, y, 224, 172, 140)
        return image
    }

    private suspend fun pageWith(image: PixelImage): PageId {
        val document = repository.create(title = "Selfie", isDraft = false)
        val id = Ids.page()
        val file = temp.store.originalFile(document.id, id).apply {
            parentFile?.mkdirs()
            writeBytes(RawCodec.encode(image, 95))
        }
        repository.addPage(
            document.id, file.absolutePath, "h", "capture", pageId = id, width = image.width, height = image.height,
        )
        return id
    }

    @Test
    fun a_face_finder_that_throws_leaves_the_picture_open_with_no_faces_looked_for() = runTest {
        val broken = IdPhotoMaker(
            repository,
            renderer,
            RawCodec,
            IdPhotoExporter(RawCodec, dispatchers),
            temp.store,
            dispatchers,
            faceFinder = FaceFinder { error("the detector broke") },
        )

        val source = broken.load(pageWith(picture())).getOrNull()

        assertThat(source).isNotNull()
        assertThat(source!!.image.width).isEqualTo(400)
        assertThat(source.faces).isNull()
    }

    @Test
    fun the_page_is_loaded_as_the_person_framed_it_with_no_filter() = runTest {
        val id = pageWith(picture())

        val source = maker.load(id).getOrNull()!!

        assertThat(source.image.width).isEqualTo(400)
        assertThat(source.image.height).isEqualTo(500)
        assertThat(source.image.red(200, 200)).isEqualTo(224)
    }

    @Test
    fun a_photograph_and_a_sheet_are_made_at_the_presets_size_and_written_as_files() = runTest {
        val preset = IdPhotoPresets.byId("uk_passport")!!
        val source = maker.load(pageWith(picture())).getOrNull()!!
        val crop = CropRect(80f, 40f, 250f, 250f / preset.aspect)

        val made = maker.make(
            source.image,
            crop,
            preset,
            BackgroundChoice.Colour(preset.backgroundRgb),
            PrintSheet.Sheet.FOUR_BY_SIX,
        ).getOrNull()!!

        assertThat(made.photo.width).isEqualTo(preset.widthPx)
        assertThat(made.photo.height).isEqualTo(preset.heightPx)
        assertThat(made.photoFile.isFile).isTrue()
        assertThat(made.photoFile.readBytes().size).isEqualTo(made.photoJpeg.size)
        assertThat(made.fits).isTrue()
        assertThat(made.copies).isEqualTo(8)
        assertThat(made.sheetFile!!.isFile).isTrue()
        val sheet = RawCodec.decode(made.sheetJpeg!!)!!
        assertThat(sheet.width).isEqualTo(1200)
        assertThat(sheet.height).isEqualTo(1800)
        // The sheet's size travels with it, so filing it needs no second decode.
        assertThat(made.sheetWidth).isEqualTo(sheet.width)
        assertThat(made.sheetHeight).isEqualTo(sheet.height)
    }

    @Test
    fun no_sheet_is_made_unless_one_is_asked_for() = runTest {
        val preset = IdPhotoPresets.byId("canada_passport")!!
        val source = maker.load(pageWith(picture())).getOrNull()!!

        val crop = CropRect(60f, 20f, 280f, 280f / preset.aspect)

        val made = maker.make(source.image, crop, preset, BackgroundChoice.Keep, null).getOrNull()!!

        assertThat(made.sheetFile).isNull()
        assertThat(made.copies).isEqualTo(0)
        assertThat(made.sheetWidth).isEqualTo(0)
        assertThat(made.backgroundReplaced).isFalse()
    }

    @Test
    fun saving_to_the_library_files_the_photograph_and_the_sheet_as_two_pages_that_keep_their_pixels() = runTest {
        val preset = IdPhotoPresets.byId("uk_passport")!!
        val source = maker.load(pageWith(picture())).getOrNull()!!
        val made = maker.make(
            source.image,
            CropRect(80f, 40f, 250f, 250f / preset.aspect),
            preset,
            BackgroundChoice.Keep,
            PrintSheet.Sheet.A4,
        ).getOrNull()!!

        val id = maker.saveToLibrary(made, "ID photo").getOrNull()!!

        val document = repository.document(id)!!
        assertThat(document.docType).isEqualTo(DocumentType.PHOTO)
        assertThat(document.sourceMode).isEqualTo(SourceMode.PHOTO)
        val pages = repository.pages(id)
        assertThat(pages).hasSize(2)
        assertThat(pages.map { it.recipe.filter.id }).containsExactly(FilterIds.ORIGINAL, FilterIds.ORIGINAL)
        assertThat(pages[0].width).isEqualTo(preset.widthPx)
        assertThat(java.io.File(pages[0].originalPath).readBytes().size).isEqualTo(made.photoJpeg.size)
        assertThat(pages[1].width).isEqualTo(2480)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.editor.impl

import androidx.core.graphics.createBitmap
import androidx.lifecycle.SavedStateHandle
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.domain.document.PageOperations
import app.openscanner.core.domain.filter.FilterRegistry
import app.openscanner.core.domain.imaging.FilterSwatches
import app.openscanner.core.domain.imaging.PageRenderer
import app.openscanner.core.domain.imaging.RenderPipeline
import app.openscanner.core.domain.ocr.OcrJob
import app.openscanner.core.domain.quality.PageQualities
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeImageOps
import app.openscanner.core.testing.FakeTrashItemDao
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.TestViewModelFactory
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import app.openscanner.engine.ocr.RecognizerRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The review screen in every variant of the matrix (M1 plan 1.1-11).
 *
 * ## The one screenshot test that has to provide a render, and why that is easy
 *
 * `ReviewScreen` draws `CropEditorSurface` only when `state.imagePath != null`, and that path comes from
 * `PageRenderer.render(page)`. So unlike every other screen here, the test cannot just supply rows — it has
 * to make the renderer succeed.
 *
 * **A cached render is the honest way to do that.** `PageRenderer.render` checks the cache first and returns
 * the existing file without invoking the pipeline at all, and `renderKey(page, recipe)` is public and
 * deterministic — a hash of the recipe plus the file prefix — so the test can compute the exact path the
 * renderer will look for and write a real PNG there. The `RenderPipeline` is therefore empty, which is
 * correct rather than a shortcut: **the pipeline never runs**, so stubbing it would be describing a code path
 * this screenshot does not exercise. What is being pinned is the *editor's* layout. The image behind it is a small
 * page-shaped picture: the crop surface draws the picture at its own size (so the drawn crop is the saved one), so a
 * one-pixel picture would draw as a dot.
 *
 * ## What this pins
 *
 * The crop surface, the enhance panel with the filter strip, the page strip and the toolbar. Phase 1.5
 * rebuilds all of it against the `Review`/`ReviewLight` artboards, and this baseline is what will show that
 * rebuild as a diff rather than as a claim.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReviewScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @get:Rule
    val temp = TemporaryFileStoreRule()

    private var created: ReviewViewModel? = null

    /** The crop editor over the original, with the toolbar that goes with it (M1 1.5-05..07). */
    @Test
    fun reviewCrop() {
        reviewEditor(capture = false)
        created!!.onAction(ReviewAction.EnterCrop)
        // The crop surface decodes its picture on the IO dispatcher and draws the page and its corners once it lands; give the
        // decode its moment and let the result reach the main thread, so the baseline is the editor and not its first frame.
        repeat(SETTLE_ROUNDS) {
            Thread.sleep(SETTLE_STEP_MS)
            screenshot.compose.waitForIdle()
        }
        screenshot.capture("review_crop")
    }

    /** The eraser with one stroke rubbed across the page, and its toolbar with the wand (M1 1.19-02). */
    @Test
    fun reviewEraser() {
        reviewEditor(capture = false)
        created!!.onAction(ReviewAction.EnterErase)
        created!!.onAction(
            ReviewAction.AddStroke(
                app.openscanner.core.domain.ops.BrushStroke(
                    30,
                    listOf(
                        200 to 300, 600 to 340,
                        800 to 320,
                    ),
                ),
            ),
        )
        screenshot.capture("review_eraser")
    }

    /** The blur brush with one stroke over the page, pixelated, and its toolbar (FR-EDT-018). Baselines are not recorded here. */
    @Test
    fun reviewBlur() {
        reviewEditor(capture = false)
        created!!.onAction(ReviewAction.EnterBlur)
        created!!.onAction(ReviewAction.SetBlurMode(app.openscanner.core.domain.ops.BlurMode.PIXELATE))
        created!!.onAction(
            ReviewAction.AddBlurStroke(
                app.openscanner.core.domain.ops.BrushStroke(
                    30,
                    listOf(
                        200 to 300, 600 to 340,
                        800 to 320,
                    ),
                ),
            ),
        )
        screenshot.capture("review_blur")
    }

    @Test
    fun reviewEditor() = reviewEditor(capture = true)

    private fun reviewEditor(capture: Boolean) {
        val store = FakeDocumentStore()
        val dispatchers = TestDispatchers(eager = true)
        val repository = DocumentRepository(
            documents = store.documents,
            pages = store.pages,
            versions = store.versions,
            fileStore = temp.store,
            dispatchers = dispatchers,
        )
        val renderer = PageRenderer(temp.store, RenderPipeline(emptyList()), dispatchers)
        val documentId = seedDocument(store)
        val page = runBlocking { addPage(repository, renderer, documentId, index = 0) }

        // The screen builds its ViewModel from the graph now (1.1-19 step 5), so the test supplies the
        // factory through the same seam the shell uses. The ViewModel is the real one.
        val factory = TestViewModelFactory(
            ReviewViewModel::class to {
                ReviewViewModel(
                    documentId, page.id, SavedStateHandle(), repository, renderer, PageOperations(repository), { _, _ -> null },
                    FilterSwatches(renderer, FakeImageOps(), temp.store, dispatchers),
                    PageQualities(
                        OcrJob(RecognizerRegistry(emptyList()), temp.store, { OsResult.success(Unit) }, dispatchers),
                    ),
                    trash = TrashRepository(FakeTrashItemDao(), repository, emptySet(), dispatchers),
                    folders = FolderRepository(folders = store.folders, documents = store.documents, dispatchers = dispatchers),
                    filters = FilterRegistry.defaults().all,
                )
                    .also { created = it }
            },
        )
        screenshot.setContent {
            LocalViewModelFactoryProvider(factory) {
                ReviewScreen(
                    documentId = documentId,
                    startPageId = page.id,
                    filters = FilterRegistry.defaults().all,
                    onDone = {},
                    onAddPages = {},
                    onRetake = {},
                )
            }
        }
        if (capture) screenshot.capture("review_editor")
    }

    private fun seedDocument(store: FakeDocumentStore): DocumentId {
        val documentId = Ids.document()
        store.seedDocument(
            DocumentEntity(
                id = documentId.value,
                kind = "SCAN",
                title = "Invoice March",
                docType = "document",
                typeConfidence = null,
                pageCount = 1,
                sizeBytes = 148_000,
                pinned = false,
                color = null,
                sourceMode = "document",
                processingState = "IDLE",
                createdAt = UPDATED_AT,
                updatedAt = UPDATED_AT,
                trashedAt = null,
                isDraft = false,
            ),
        )
        return documentId
    }

    /**
     * Adds a page **and gives it a cached render**, so the editor has an image to draw.
     *
     * The render path is the one the production renderer will look for — computed with the renderer's own
     * public `renderKey`, not guessed — so the cache check hits and the empty pipeline is never reached.
     */
    private suspend fun addPage(
        repository: DocumentRepository,
        renderer: PageRenderer,
        documentId: DocumentId,
        index: Int,
    ): app.openscanner.core.model.Page {
        val pageId = Ids.page()
        val original = temp.store.originalFile(documentId, pageId)
        original.parentFile?.mkdirs()
        original.writeBytes(PAGE_PNG)

        val page = repository.addPage(
            documentId = documentId,
            originalPath = original.absolutePath,
            originalHash = "hash-$index",
            engineVersion = "test",
            width = RENDER_WIDTH,
            height = RENDER_HEIGHT,
            pageId = pageId,
        )
        val renderFile = temp.store.renderFile(documentId, pageId, renderer.renderKey(page, page.recipe))
        renderFile.parentFile?.mkdirs()
        renderFile.writeBytes(PAGE_PNG)
        return page
    }

    companion object {
        private const val UPDATED_AT = 1_760_000_000_000L

        /** How long the crop capture waits for its picture: ten rounds of 50 ms, far more than one small PNG takes to decode. */
        private const val SETTLE_ROUNDS = 10
        private const val SETTLE_STEP_MS = 50L

        /**
         * A page-shaped picture (the page's proportions at a tenth of its size): pale paper with a few dark lines of "text".
         * The crop surface and the result view draw the picture at its own size, so the drawn crop is the saved one (S5); a
         * one-pixel picture would draw as a dot and collapse the crop corners onto it.
         */
        private val PAGE_PNG: ByteArray by lazy {
            val bitmap = createBitmap(
                RENDER_WIDTH / 10,
                RENDER_HEIGHT / 10,
                android.graphics.Bitmap.Config.ARGB_8888,
            )
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.rgb(0xF6, 0xF3, 0xEC))
            val ink = android.graphics.Paint().apply { color = android.graphics.Color.rgb(0x5A, 0x55, 0x4E) }
            for (line in 0 until 12) {
                val top = 18f + line * 12f
                canvas.drawRect(12f, top, if (line % 4 == 3) 70f else 112f, top + 4f, ink)
            }
            java.io.ByteArrayOutputStream().also { out ->
                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                bitmap.recycle()
            }.toByteArray()
        }

        /** A4-ish proportions, so the crop surface is not a square and a rotation bug would show. */
        private const val RENDER_WIDTH = 1240
        private const val RENDER_HEIGHT = 1754

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}

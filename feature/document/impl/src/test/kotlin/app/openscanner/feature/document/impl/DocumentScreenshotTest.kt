// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Ids
import app.openscanner.core.testing.trashOver
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.SCREENSHOT_NOW
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.TestViewModelFactory
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The document screen in every variant of the matrix (M1 plan 1.1-11).
 *
 * Like the library's, this screen builds its own ViewModel from the repository it is handed, so the test
 * photographs real state rather than a screen given a list — which is what `core:testing: FakeDocumentStore`
 * made possible (1.1-24). Pages are added through `DocumentRepository.addPage` rather than seeded, because
 * the screen reads the denormalised `pageCount` and the page rows together; a seeded row would leave the two
 * disagreeing and the baseline would pin that disagreement.
 *
 * ## Two states
 *
 * A document with pages is the screen's normal shape: the page grid, the header's page count and the action
 * row. A document with none is the state a finished-but-empty capture leaves behind, and it is a different
 * layout rather than the same one with no children.
 *
 * ## What is deliberately not here
 *
 * The details sheet and the rename sheet are **one action away**, not one state away: reaching them means
 * driving the semantics tree, and this class runs under `ParameterizedRobolectricTestRunner` where the
 * captured frame is the whole assertion. `DocumentDetailsTest` covers what those two sheets do; when
 * `OsScreenshotRule` grows a way to perform an action before capture, the two sheets belong here as two more
 * baselines rather than as a second test class.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DocumentScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @get:Rule
    val temp = TemporaryFileStoreRule()

    private fun screen(pageCount: Int) {
        val store = FakeDocumentStore()
        val dispatchers = TestDispatchers(eager = true)
        val repository = DocumentRepository(
            documents = store.documents,
            pages = store.pages,
            versions = store.versions,
            fileStore = temp.store,
            dispatchers = dispatchers,
            now = { SCREENSHOT_NOW },
        )
        val documentId = seedDocument(store, pageCount)
        val actions = DocumentActions(repository, dispatchers)
        // `addPage` is suspend because the repository writes on its IO dispatcher, and the pages have to
        // exist *before* `setContent` — a JUnit test body is not a coroutine, so this is where one is
        // needed. `runBlocking` rather than `runTest`: the work is already dispatcher-free under
        // `UnconfinedTestDispatcher`, and `runTest`'s scope would end here and take the flows with it.
        runBlocking { repeat(pageCount) { index -> addPage(repository, documentId, index) } }

        screenshot.setContent {
            // The screen builds its ViewModel from the graph now (1.1-19 step 5), so the test supplies the
            // factory through the same seam the shell uses. The ViewModel is the real one; only its
            // dependencies come from the fake store.
            val factory = TestViewModelFactory(
                DocumentViewModel::class to {
                    DocumentViewModel(
                        documentId, repository, actions, noOcr(), noFields(repository), noExtracted(),
                        PageMoves(repository), noSeparators(), noCustomFields(), suggestionActionsOver(repository),
                        trashOver(repository),
                    )
                },
            )
            LocalViewModelFactoryProvider(factory) {
                DocumentScreen(
                    documentId = documentId,
                    onBack = {},
                )
            }
        }
    }

    @Test
    fun documentWithPages() {
        screen(pageCount = 6)
        screenshot.capture("document_with_pages")
    }

    @Test
    fun documentEmpty() {
        // A capture session that was finished without a page, or a document whose pages were all deleted.
        // `DocumentScreen` draws its empty state from `pages.isEmpty()`, so this is a distinct layout.
        screen(pageCount = 0)
        screenshot.capture("document_empty")
    }

    private fun seedDocument(store: FakeDocumentStore, pageCount: Int): DocumentId {
        val documentId = Ids.document()
        store.seedDocument(
            DocumentEntity(
                id = documentId.value,
                kind = "SCAN",
                title = "Invoice March",
                docType = "document",
                typeConfidence = null,
                pageCount = pageCount,
                sizeBytes = 412_000,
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
     * Adds a page the way the camera does, so `pageCount` is maintained by the repository's counter refresh.
     *
     * The original is a real file with real bytes, because the grid decodes it: Coil reads `originalPath`
     * (real thumbnails arrive in 1.5-04) and a path with no file behind it renders as the placeholder, which
     * is a different baseline from the one a user sees.
     */
    private suspend fun addPage(repository: DocumentRepository, documentId: DocumentId, index: Int) {
        val pageId = Ids.page()
        val file = temp.store.originalFile(documentId, pageId)
        file.parentFile?.mkdirs()
        file.writeBytes(ONE_PIXEL_PNG)
        repository.addPage(
            documentId = documentId,
            originalPath = file.absolutePath,
            originalHash = "hash-$index",
            engineVersion = "test",
            pageId = pageId,
        )
    }

    companion object {
        private const val UPDATED_AT = 1_760_000_000_000L

        /**
         * A 1×1 PNG, so Coil has bytes to decode.
         *
         * A tiny image rather than a scan fixture: this pins the screen's *layout*, and a large photograph
         * would make the baseline depend on a downsampling decision that 1.5-04 replaces.
         */
        private val ONE_PIXEL_PNG: ByteArray = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15.toByte(), 0xC4.toByte(),
            0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
            0x54, 0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00,
            0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0x00,
            0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(),
            0x42, 0x60, 0x82.toByte(),
        )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}

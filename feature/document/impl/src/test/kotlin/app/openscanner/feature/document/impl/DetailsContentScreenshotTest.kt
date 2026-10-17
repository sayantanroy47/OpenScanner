// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.model.Ids
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.ThemeVariant
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The details sheet's colour label, in every variant of the matrix (M2 2.1, FR-LIB-002): nothing chosen, and one of the five
 * colours chosen.
 *
 * The sheet's content is drawn without its `ModalBottomSheet`, because a bottom sheet lives in its own window that the screenshot
 * does not capture. `DetailsContent` is the same content the sheet shows, so the chips and their states are what is photographed.
 *
 * Baselines are not recorded here: the build pass records them (no Gradle in the implementation phase).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DetailsContentScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @get:Rule
    val temp = TemporaryFileStoreRule()

    private fun sheet(color: String?) {
        val store = FakeDocumentStore()
        val dispatchers = TestDispatchers(eager = true)
        val repository = DocumentRepository(
            documents = store.documents,
            pages = store.pages,
            versions = store.versions,
            fileStore = temp.store,
            dispatchers = dispatchers,
            now = { UPDATED_AT },
        )
        val documentId = Ids.document()
        store.seedDocument(
            DocumentEntity(
                id = documentId.value,
                kind = "SCAN",
                title = "Electricity bill",
                docType = "receipt",
                typeConfidence = null,
                pageCount = 2,
                sizeBytes = 183_000,
                pinned = false,
                color = color,
                sourceMode = "document",
                processingState = "DONE",
                createdAt = UPDATED_AT,
                updatedAt = UPDATED_AT,
                trashedAt = null,
                isDraft = false,
            ),
        )
        val document = runBlocking { repository.document(documentId) }!!
        screenshot.setContent {
            DetailsContent(
                document = document,
                onRename = {},
                onFields = {},
                onMerge = {},
                onInsertFile = {},
                onDelete = {},
                onSplit = {},
                onColor = {},
            )
        }
    }

    @Test
    fun detailsColourNotChosen() {
        sheet(color = null)
        screenshot.capture("details_colour_none")
    }

    @Test
    fun detailsColourChosen() {
        sheet(color = "SAGE")
        screenshot.capture("details_colour_sage")
    }

    companion object {
        private const val UPDATED_AT = 1_760_000_000_000L

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}

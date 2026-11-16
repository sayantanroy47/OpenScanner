// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.library.LibraryViewSettings
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExporterRegistry
import app.openscanner.core.domain.export.PageSource
import app.openscanner.core.domain.organize.OrganizeActions
import app.openscanner.core.domain.suggest.SuggestionRepository
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeSuggestStore
import app.openscanner.core.testing.FakeTrashItemDao
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.TestViewModelFactory
import app.openscanner.core.testing.TestWindow
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The library at the three window classes, in both themes (FR-UX-008).
 *
 * A phone shows the grid in two columns, a medium window in three and an expanded window in four, and the grid's
 * width is its pane's, so this is the baseline that catches a column count that stopped following the window.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryWindowScreenshotTest(
    private val variant: ThemeVariant,
    private val window: TestWindow,
) {
    private val screenshot = OsScreenshotRule(variant, window)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @get:Rule
    val temp = TemporaryFileStoreRule()

    @Test
    fun libraryListAtWindowClass() {
        val store = FakeDocumentStore()
        listOf(
            document("Invoice March", pageCount = 3, sizeBytes = 412_000, updatedAt = T1),
            document("Receipts 2026", pageCount = 12, sizeBytes = 1_940_000, updatedAt = T2),
            document("Whiteboard notes", pageCount = 1, sizeBytes = 88_000, updatedAt = T3),
            document("Passport", pageCount = 2, sizeBytes = 233_000, updatedAt = T4),
            document("Book pp. 34-35", pageCount = 2, sizeBytes = 501_000, updatedAt = T5),
        ).forEach(store::seedDocument)
        val dispatchers = TestDispatchers(eager = true)
        val repository = DocumentRepository(
            documents = store.documents,
            pages = store.pages,
            versions = store.versions,
            fileStore = temp.store,
            dispatchers = dispatchers,
        )
        val actions = DocumentActions(repository, dispatchers)
        val folders = FolderRepository(store.folders, store.documents, dispatchers)
        val tags = TagRepository(store.tags, dispatchers)
        val exports = ExportDocument(
            ExporterRegistry(emptyList()),
            temp.store,
            PageSource { _, _, _ -> emptyList() },
            dispatchers,
        )
        val organize = OrganizeActions(repository, folders, tags, exports, dispatchers)
        val settings = TypedSettingsStore(MemoryDataStore(LibraryViewSettings.Default), LibraryViewSettings.Default)
        // Home's row reads its own view model, so the factory supplies that one with the library's.
        val home = homeTilesViewModelOverFakes(store, repository, folders, dispatchers)
        val factory = TestViewModelFactory(
            LibraryViewModel::class to {
                LibraryViewModel(
                    repository,
                    actions,
                    PageMoves(repository),
                    folders,
                    tags,
                    organize,
                    settings,
                    OutsidePdfFixtures.repository(),
                    TrashRepository(FakeTrashItemDao(), repository, emptySet(), dispatchers),
                    SuggestionRepository(FakeSuggestStore().suggestions, FakeSuggestStore().history, dispatchers),
                )
            },
            HomeTilesViewModel::class to { home },
        )
        screenshot.setContent {
            LocalViewModelFactoryProvider(factory) {
                LibraryScreen(
                    onOpenDocument = {},
                    onOpenTrash = {},
                    onScan = {},
                    onResumeDraft = {},
                    onSearch = {},
                    onOpenOutside = {},
                )
            }
        }
        screenshot.capture("library_list_${window.name.lowercase()}")
    }

    private fun document(
        title: String,
        pageCount: Int,
        sizeBytes: Long,
        updatedAt: Long,
    ) = DocumentEntity(
        id = "d_" + title.lowercase().replace(' ', '_'),
        kind = "SCAN",
        title = title,
        docType = "document",
        typeConfidence = null,
        pageCount = pageCount,
        sizeBytes = sizeBytes,
        pinned = false,
        color = null,
        sourceMode = "document",
        processingState = "IDLE",
        createdAt = updatedAt,
        updatedAt = updatedAt,
        trashedAt = null,
        isDraft = false,
    )

    companion object {
        /** Fixed stamps, so the metadata line is the same string on every machine and every run. */
        private const val T1 = 1_760_000_000_000L
        private const val T2 = 1_760_100_000_000L
        private const val T3 = 1_760_200_000_000L
        private const val T4 = 1_760_300_000_000L
        private const val T5 = 1_760_400_000_000L

        /**
         * The full matrix (theme, glass tier, direction, font scale), each variant at every window class (FR-UX-008).
         */
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun cases(): List<Array<Any>> = ThemeVariant.all.flatMap { variant ->
            TestWindow.windowClasses.map { window -> arrayOf(variant, window) }
        }
    }
}

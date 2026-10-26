// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.app.shell

import app.openscanner.core.testing.FakeSuggestStore
import app.openscanner.core.domain.suggest.SuggestionRepository
import app.openscanner.core.testing.FakeTrashItemDao
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.testing.trashOver
import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.library.LibraryViewSettings
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExporterRegistry
import app.openscanner.core.domain.export.PageSource
import app.openscanner.core.domain.organize.OrganizeActions
import app.openscanner.core.model.DocumentId
import app.openscanner.core.navigation.DocumentRoute
import app.openscanner.core.navigation.EntryInstaller
import app.openscanner.core.navigation.LibraryRoute
import app.openscanner.core.navigation.OpenScannerNavHost
import app.openscanner.core.navigation.backStackOf
import app.openscanner.core.navigation.detailPaneMetadata
import app.openscanner.core.navigation.listPaneMetadata
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.TestViewModelFactory
import app.openscanner.core.testing.TestWindow
import app.openscanner.core.testing.ThemeVariant
import app.openscanner.core.ui.LocalViewModelFactoryProvider
import app.openscanner.feature.document.impl.DocumentScreen
import app.openscanner.feature.document.impl.DocumentViewModel
import app.openscanner.feature.library.impl.HomeTilesViewModel
import app.openscanner.feature.library.impl.LibraryScreen
import app.openscanner.feature.library.impl.LibraryViewModel
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The library with a document open beside it, at the three window classes and in both themes (FR-UX-008, FR-VWR-011).
 *
 * The navigation host is the real one, with the real list and detail screens installed the way the features install
 * them. The scene decides the arrangement: on a phone the document alone, on a wide window the library and the document
 * side by side at the list pane's preferred width. The scene's own rules are tested in `core:navigation`
 * (`ListDetailSceneTest`); this baseline is what the two panes look like together.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ListDetailScreenshotTest(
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
    fun libraryWithDocumentOpen() {
        val store = FakeDocumentStore()
        store.seedDocument(document("Invoice March", pageCount = 3, updatedAt = T1))
        store.seedDocument(document("Receipts 2026", pageCount = 12, updatedAt = T2))
        store.seedDocument(document("Passport", pageCount = 2, updatedAt = T3))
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
        val open = DocumentId(OPEN_ID)
        // The library draws Home's row above its grid, which reads its own view model, so the factory supplies that one too.
        val home = homeTilesViewModelOverFakes(store, repository, folders, dispatchers)
        val factory = TestViewModelFactory(
            HomeTilesViewModel::class to { home },
            LibraryViewModel::class to {
                LibraryViewModel(
                    repository,
                    actions,
                    PageMoves(repository),
                    folders,
                    tags,
                    organize,
                    settings,
                    noOutsidePdfs(),
                    TrashRepository(FakeTrashItemDao(), repository, emptySet(), dispatchers),
                    SuggestionRepository(FakeSuggestStore().suggestions, FakeSuggestStore().history, dispatchers),
                )
            },
            DocumentViewModel::class to {
                DocumentViewModel(
                    open,
                    repository,
                    actions,
                    noOcr(),
                    noFields(repository),
                    noExtracted(),
                    PageMoves(repository),
                    noSeparators(),
                    noCustomFields(),
                    suggestionActionsOver(repository),
                    trashOver(repository),
                )
            },
        )
        val stack = backStackOf(LibraryRoute, DocumentRoute(OPEN_ID))
        screenshot.setContent {
            LocalViewModelFactoryProvider(factory) {
                OpenScannerNavHost(backStack = stack, installers = listOf(ListDetailInstaller()))
            }
        }
        screenshot.capture("library_document_list_detail_${window.name.lowercase()}")
    }

    private fun document(title: String, pageCount: Int, updatedAt: Long) = DocumentEntity(
        id = "d_" + title.lowercase().replace(' ', '_'),
        kind = "SCAN",
        title = title,
        docType = "document",
        typeConfidence = null,
        pageCount = pageCount,
        sizeBytes = 412_000,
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
        private const val OPEN_ID = "d_invoice_march"
        private const val T1 = 1_760_000_000_000L
        private const val T2 = 1_760_100_000_000L
        private const val T3 = 1_760_200_000_000L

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

/**
 * The two real screens, installed the way the features install theirs: the library as the list, the document as its
 * detail.
 */
private class ListDetailInstaller : EntryInstaller {
    override fun EntryProviderScope<NavKey>.install() {
        entry<LibraryRoute>(metadata = listPaneMetadata()) {
            LibraryScreen(
                onOpenDocument = {},
                onOpenTrash = {},
                onScan = {},
                onResumeDraft = {},
                onSearch = {},
                onOpenOutside = {},
            )
        }
        entry<DocumentRoute>(metadata = detailPaneMetadata()) { route ->
            DocumentScreen(documentId = DocumentId(route.documentId), onBack = {})
        }
    }
}

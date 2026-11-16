// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.database.FolderEntity
import app.openscanner.core.database.TagEntity
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.library.LibraryViewSettings
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExporterRegistry
import app.openscanner.core.domain.export.PageSource
import app.openscanner.core.domain.organize.OrganizeActions
import app.openscanner.core.domain.suggest.SuggestionRepository
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FolderId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeSuggestStore
import app.openscanner.core.testing.FakeTrashItemDao
import app.openscanner.core.testing.OsScreenshotRule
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
 * The library screen in every variant of the matrix (M1 plan 1.1-11).
 *
 * **This is the first screenshot test in the project that photographs real state rather than a screen
 * handed a list.** `LibraryScreen` builds its own `LibraryViewModel` from the repository it is given, so
 * the test cannot pass a `LibraryUiState` in; it has to build a repository, put rows in it and let the
 * screen read them. That is what `core:testing: FakeDocumentStore` made possible — before it, the only
 * way to get a `DocumentRepository` was a real device, because `sqlite-bundled` ships no host-JVM native
 * library (see 1.1-24's note).
 *
 * ## Why the states are four and not one
 *
 * The plan asks for "Library" as a screen, and this screen has four layouts rather than one layout with
 * different text: nothing yet (the empty state that teaches the first scan), a list of documents, a list
 * with the trash chip in the title row, and the draft-recovery banner above the list. Each is a distinct
 * arrangement of the same components, so each gets a baseline.
 *
 * ## What a baseline here would catch
 *
 * The matrix is both themes × three glass tiers × LTR/RTL × one large-font pass. A tier that stopped
 * being passed to a surface, a row that overflowed at 200 %, a stack thumbnail that drew the wrong page
 * count, an RTL layout that put the delete affordance on top of the title — all of those are pixel
 * differences and none of them fails a behavioural test.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LibraryScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @get:Rule
    val temp = TemporaryFileStoreRule()

    // `seed` is the last parameter so that `screen { store -> ... }` (a trailing lambda) seeds the store.

    /**
     * Built per test rather than once per class, because a screenshot's arrange step differs: the empty
     * state needs no rows and the list needs five. A shared store would let one test's rows leak into
     * another's baseline, and a baseline that depends on test order is worse than no baseline.
     */
    private fun screen(
        arrange: (LibraryViewModel) -> Unit = {},
        seed: (FakeDocumentStore) -> Unit = {},
    ) {
        val store = FakeDocumentStore()
        seed(store)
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
        // The screen builds its ViewModel from the graph now (1.1-19 step 5), so the test supplies the
        // factory through the same seam the shell uses. The ViewModel is the real one; only its
        // dependencies come from the fake store above. `arrange` drives it into the state being photographed.
        val viewModel = LibraryViewModel(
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
        arrange(viewModel)
        // The screen also draws Home's row, which reads its own view model, so the factory supplies that one too.
        val home = homeTilesViewModelOverFakes(store, repository, folders, dispatchers)
        val factory = TestViewModelFactory(
            LibraryViewModel::class to { viewModel },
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
    }

    @Test
    fun libraryEmpty() {
        // Nothing scanned yet, and no draft to recover. This is the first screen a new user sees, and the
        // only one that has an `OsPrimaryButton` in the middle of it.
        screen()
        screenshot.capture("library_empty")
    }

    @Test
    fun libraryList() {
        screen { store ->
            store.seedDocument(document("Invoice March", pageCount = 3, sizeBytes = 412_000, updatedAt = T1))
            store.seedDocument(document("Receipts 2026", pageCount = 12, sizeBytes = 1_940_000, updatedAt = T2))
            store.seedDocument(document("Whiteboard notes", pageCount = 1, sizeBytes = 88_000, updatedAt = T3))
            store.seedDocument(document("Passport", pageCount = 2, sizeBytes = 233_000, updatedAt = T4))
            store.seedDocument(document("Book pp. 34-35", pageCount = 2, sizeBytes = 501_000, updatedAt = T5))
        }
        screenshot.capture("library_list")
    }

    @Test
    fun libraryWithTrash() {
        // The title row's trailing chip appears only when the trash is not empty, so this state exists to
        // pin the one part of the header that is conditional.
        screen { store ->
            store.seedDocument(document("Invoice March", pageCount = 3, sizeBytes = 412_000, updatedAt = T1))
            store.seedDocument(
                document("Deleted receipt", pageCount = 1, sizeBytes = 90_000, updatedAt = T2)
                    .copy(trashedAt = T3),
            )
        }
        screenshot.capture("library_with_trash")
    }

    @Test
    fun libraryDraftRecovery() {
        // A capture session that survived process death (FR-CAP-011). The banner sits between the search
        // field and the list, so it moves everything below it — which is exactly the kind of change a
        // single-state baseline would not see.
        screen { store ->
            store.seedDocument(document("Invoice March", pageCount = 3, sizeBytes = 412_000, updatedAt = T1))
            store.seedDocument(
                document("Unfinished scan", pageCount = 2, sizeBytes = 0, updatedAt = T2)
                    .copy(isDraft = true),
            )
        }
        screenshot.capture("library_draft_recovery")
    }

    // ------------------------------------------------------------ M2 2.1: organising

    @Test
    fun libraryInFolder() {
        // A folder's own view (FR-LIB-002): the breadcrumb above the toolbar, the subfolder as a tile, and the documents in it.
        screen(
            seed = { store ->
                seedFolders(store)
                val invoice = document("Invoice March", pageCount = 3, sizeBytes = 412_000, updatedAt = T1)
                store.seedDocument(invoice.copy(folderId = "f_work"))
                store.seedDocument(document("Receipts 2026", pageCount = 12, sizeBytes = 1_940_000, updatedAt = T2))
            },
            arrange = { viewModel -> viewModel.onAction(LibraryAction.OpenFolder(FolderId("f_work"))) },
        )
        screenshot.capture("library_in_folder")
    }

    @Test
    fun libraryListLayout() {
        // The same documents as the grid, laid out as rows (FR-LIB-003).
        screen(
            seed = { store -> seedDocuments(store) },
            arrange = { viewModel -> viewModel.onAction(LibraryAction.ChangeLayout(LibraryLayout.LIST)) },
        )
        screenshot.capture("library_list_layout")
    }

    @Test
    fun libraryFilterSheet() {
        screen(
            seed = { store ->
                seedDocuments(store)
                runBlocking { store.tags.insert(TagEntity(id = "t_tax", name = "Tax", createdAt = T1)) }
            },
            arrange = { viewModel -> viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.Filter)) },
        )
        screenshot.capture("library_filter_sheet")
    }

    @Test
    fun libraryTagPicker() {
        screen(
            seed = { store ->
                seedDocuments(store)
                runBlocking { store.tags.insert(TagEntity(id = "t_tax", name = "Tax", createdAt = T1)) }
                runBlocking { store.tags.insert(TagEntity(id = "t_home", name = "Home", createdAt = T1)) }
            },
            arrange = { viewModel ->
                viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("d_invoice_march")))
                viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("d_receipts_2026")))
                viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.Tags))
            },
        )
        screenshot.capture("library_tag_picker")
    }

    @Test
    fun libraryFolderPicker() {
        screen(
            seed = { store ->
                seedFolders(store)
                seedDocuments(store)
            },
            arrange = { viewModel ->
                viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("d_invoice_march")))
                viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.MoveSelection))
            },
        )
        screenshot.capture("library_folder_picker")
    }

    @Test
    fun librarySelectionBar() {
        // Two documents chosen with a long press: the glass bar with Move, Tag, Share and the overflow above the dock.
        screen(
            seed = { store -> seedDocuments(store) },
            arrange = { viewModel ->
                viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("d_invoice_march")))
                viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("d_receipts_2026")))
            },
        )
        screenshot.capture("library_selection_bar")
    }

    /** The five documents the list scenes show, with the stamps the list's groups read. */
    private fun seedDocuments(store: FakeDocumentStore) {
        store.seedDocument(document("Invoice March", pageCount = 3, sizeBytes = 412_000, updatedAt = T1))
        store.seedDocument(document("Receipts 2026", pageCount = 12, sizeBytes = 1_940_000, updatedAt = T2))
        store.seedDocument(document("Whiteboard notes", pageCount = 1, sizeBytes = 88_000, updatedAt = T3))
        store.seedDocument(document("Passport", pageCount = 2, sizeBytes = 233_000, updatedAt = T4))
        store.seedDocument(document("Book pp. 34-35", pageCount = 2, sizeBytes = 501_000, updatedAt = T5))
    }

    /** A folder with a subfolder, so the folder view has a tile and a breadcrumb to draw. */
    private fun seedFolders(store: FakeDocumentStore) {
        runBlocking {
            store.folders.insert(folderRow("f_work", parent = null, name = "Work"))
            store.folders.insert(folderRow("f_tax", parent = "f_work", name = "Tax 2026"))
        }
    }

    private fun folderRow(id: String, parent: String?, name: String) =
        FolderEntity(id = id, parentId = parent, name = name, color = null, createdAt = T1, updatedAt = T1)

    /**
     * A document row, with the fields the row actually renders meaning something.
     *
     * `pageCount` drives the stack thumbnail's badge and the plural string; `sizeBytes` and `updatedAt`
     * are the metadata line; `processingState` decides whether a status badge is drawn at all. Ids are
     * derived from the title so a diff names the row that moved.
     */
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

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.testing.FakeTrashItemDao
import app.openscanner.core.data.folder.FolderContents
import app.openscanner.core.database.OcrResultEntity
import app.openscanner.core.database.PageEntity
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.datastore.library.LibraryViewSettings
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.domain.document.PageMoves
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExporterRegistry
import app.openscanner.core.domain.export.PageSource
import app.openscanner.core.domain.organize.OrganizeActions
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.LibraryFilter
import app.openscanner.core.model.LibrarySort
import app.openscanner.core.model.OcrStatus
import app.openscanner.core.model.SortKey
import app.openscanner.core.model.TagId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeSuggestStore
import app.openscanner.core.domain.suggest.SuggestionRepository
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The library's state machine (M2 2.1): what the list shows for a sort, a filter, a folder and a window of rows, the selection, and
 * each bulk action with its one undo (FR-LIB-002, 003, 004). The ViewModel runs on the real repositories over the fake store.
 */
class LibraryViewModelTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val dispatchers = TestDispatchers(eager = true)
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, dispatchers, now = { 1_000L })
    }
    private val folders by lazy { FolderRepository(store.folders, store.documents, dispatchers, now = { 1_000L }) }
    private val tags by lazy { TagRepository(store.tags, dispatchers, now = { 1_000L }) }
    private val exports by lazy {
        ExportDocument(ExporterRegistry(emptyList()), temp.store, PageSource { _, _, _ -> emptyList() }, dispatchers)
    }
    private val organize by lazy { OrganizeActions(repository, folders, tags, exports, dispatchers) }
    private val settings = TypedSettingsStore(MemoryDataStore(LibraryViewSettings.Default), LibraryViewSettings.Default)

    @Before
    fun main() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @After
    fun resetMain() {
        Dispatchers.resetMain()
    }

    /** A document with [pages] real page files, so a merge has files to move. */
    private suspend fun document(title: String, pages: Int): DocumentId {
        val document = repository.create(title = title)
        repeat(pages) { index ->
            val id = Ids.page()
            val file = temp.store.originalFile(document.id, id).apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(index.toByte()))
            }
            repository.addPage(
                document.id, file.absolutePath, "h$index", "capture", pageId = id, width = 10, height = 10,
            )
        }
        return document.id
    }

    /** A bare document row, for the listing tests where the page files do not matter. */
    private suspend fun row(
        title: String,
        folder: FolderId? = null,
        pinned: Boolean = false,
        updatedAt: Long = 1L,
        size: Long = 0L,
    ) = DocumentId(title).also {
            store.seedDocument(
                app.openscanner.core.testing.doc(
                    id = title,
                    title = title,
                    folder = folder?.value,
                    pinned = pinned,
                    updatedAt = updatedAt,
                    sizeBytes = size,
                ),
            )
        }

    private suspend fun TestScope.viewModel(viewSettings: TypedSettingsStore<LibraryViewSettings> = settings): LibraryViewModel {
        val suggestStore = FakeSuggestStore()
        val viewModel = LibraryViewModel(
            repository,
            DocumentActions(repository, dispatchers),
            PageMoves(repository),
            folders,
            tags,
            organize,
            viewSettings,
            OutsidePdfFixtures.repository(),
            TrashRepository(FakeTrashItemDao(), repository, emptySet(), dispatchers),
            SuggestionRepository(suggestStore.suggestions, suggestStore.history, dispatchers),
        )
        backgroundScope.launch { viewModel.state.collect { } }
        yield()
        return viewModel
    }

    @Test
    fun a_selection_with_a_pdf_opens_the_merge_in_the_order_chosen_and_moves_no_pages() = runTest {
        val a = document("A", 1)
        val b = repository.create(title = "B", kind = DocumentKind.PDF).id
        val viewModel = viewModel()

        listOf(b, a).forEach { viewModel.onAction(LibraryAction.ToggleSelected(it)) }
        yield()
        viewModel.onAction(LibraryAction.MergeSelected)
        yield()

        assertThat(viewModel.state.value.pdfMerge).containsExactly(b, a).inOrder()
        assertThat(viewModel.state.value.selected).isEmpty()
        assertThat(repository.document(a)!!.isTrashed).isFalse()
        assertThat(repository.pages(a)).hasSize(1)

        viewModel.onAction(LibraryAction.PdfMergeOpened)
        yield()

        assertThat(viewModel.state.value.pdfMerge).isNull()
    }

    @Test
    fun documents_merge_into_the_first_chosen_in_the_order_chosen_and_the_merge_can_be_undone() = runTest {
        val a = document("A", 1)
        val b = document("B", 2)
        val c = document("C", 1)
        val viewModel = viewModel()

        listOf(c, a, b).forEach { viewModel.onAction(LibraryAction.ToggleSelected(it)) }
        yield()
        assertThat(viewModel.state.value.selected).containsExactly(c, a, b).inOrder()

        viewModel.onAction(LibraryAction.MergeSelected)
        yield()

        assertThat(repository.pages(c)).hasSize(4)
        assertThat(repository.document(a)!!.isTrashed).isTrue()
        assertThat(viewModel.state.value.selected).isEmpty()
        assertThat(viewModel.state.value.justMerged).isEqualTo(3)

        viewModel.onAction(LibraryAction.DismissMerge)
        yield()
        viewModel.onAction(LibraryAction.UndoMerge)
        yield()

        assertThat(repository.pages(c)).hasSize(1)
        assertThat(repository.pages(a)).hasSize(1)
        assertThat(repository.pages(b)).hasSize(2)
    }

    @Test
    fun discarding_the_unfinished_scan_sends_it_to_trash_and_undo_makes_it_the_unfinished_scan_again() = runTest {
        val draft = repository.create(title = "Scan 12 Oct", isDraft = true)
        val page = Ids.page()
        val file = temp.store.originalFile(draft.id, page).apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1))
        }
        repository.addPage(draft.id, file.absolutePath, "h", "capture", pageId = page, width = 10, height = 10)
        val viewModel = viewModel()
        yield()
        assertThat(viewModel.state.value.recoverableDraft?.id).isEqualTo(draft.id)

        viewModel.onAction(LibraryAction.DiscardDraft(draft.id))
        yield()

        // In Trash, not purged (Y1 + Y2): the files are still there, and Trash counts it.
        assertThat(repository.document(draft.id)!!.isTrashed).isTrue()
        assertThat(file.isFile).isTrue()
        assertThat(viewModel.state.value.recoverableDraft).isNull()
        assertThat(viewModel.state.value.discardedScan?.id).isEqualTo(draft.id)
        assertThat(viewModel.state.value.trashCount).isEqualTo(1)

        viewModel.onAction(LibraryAction.DismissUndo)
        viewModel.onAction(LibraryAction.UndoTrash(listOf(draft.id)))
        yield()
        assertThat(viewModel.state.value.recoverableDraft?.id).isEqualTo(draft.id)
    }

    @Test
    fun choosing_again_takes_a_document_out_and_trashing_the_choice_has_one_undo() = runTest {
        val a = document("A", 1)
        val b = document("B", 1)
        val viewModel = viewModel()

        viewModel.onAction(LibraryAction.ToggleSelected(a))
        viewModel.onAction(LibraryAction.ToggleSelected(b))
        viewModel.onAction(LibraryAction.ToggleSelected(a))
        yield()
        assertThat(viewModel.state.value.selected).containsExactly(b)

        viewModel.onAction(LibraryAction.ToggleSelected(a))
        viewModel.onAction(LibraryAction.TrashSelected)
        yield()
        assertThat(viewModel.state.value.lastTrashedCount).isEqualTo(2)

        val ids = viewModel.state.value.lastTrashedIds
        viewModel.onAction(LibraryAction.DismissUndo)
        yield()
        viewModel.onAction(LibraryAction.UndoTrash(ids))
        yield()
        assertThat(repository.document(a)!!.isTrashed).isFalse()
        assertThat(repository.document(b)!!.isTrashed).isFalse()
    }

    @Test
    fun the_grid_lists_the_unpinned_documents_and_the_pinned_row_lists_the_pinned_ones() = runTest {
        row("Alpha", pinned = true)
        row("Beta")
        val viewModel = viewModel()
        yield()

        assertThat(viewModel.state.value.pinned.map { it.title }).containsExactly("Alpha")
        assertThat(viewModel.state.value.documents.map { it.title }).containsExactly("Beta")
        assertThat(viewModel.state.value.total).isEqualTo(1)
    }

    @Test
    fun changing_the_sort_reorders_the_list_and_is_kept_for_the_next_launch() = runTest {
        row("beta", size = 10)
        row("Alpha", size = 30)
        val viewModel = viewModel()

        viewModel.onAction(LibraryAction.ChangeSort(LibrarySort(SortKey.NAME, descending = false)))
        yield()
        assertThat(viewModel.state.value.documents.map { it.title }).containsExactly("Alpha", "beta").inOrder()
        assertThat(settings.get().sortKey).isEqualTo("NAME")
        assertThat(settings.get().descending).isFalse()

        viewModel.onAction(LibraryAction.ChangeSort(LibrarySort(SortKey.SIZE, descending = true)))
        yield()
        assertThat(viewModel.state.value.documents.map { it.title }).containsExactly("Alpha", "beta").inOrder()
    }

    @Test
    fun a_settings_write_that_throws_is_said_as_a_failed_notice_and_the_library_stays_up() = runTest {
        // The disk refuses with a failure the settings store does not catch (only IO errors are caught there), so the ViewModel's guard
        // must catch it: without it the launch throws and the app ends.
        val viewModel = viewModel(viewSettings = TypedSettingsStore(BrokenDataStore(LibraryViewSettings.Default), LibraryViewSettings.Default))

        viewModel.onAction(LibraryAction.ChangeLayout(LibraryLayout.LIST))
        yield()

        assertThat(viewModel.state.value.notice?.kind).isEqualTo(NoticeKind.FAILED)
        assertThat(viewModel.state.value.notice?.undoable).isFalse()
    }

    @Test
    fun the_layout_choice_is_kept_in_the_settings() = runTest {
        val viewModel = viewModel()

        viewModel.onAction(LibraryAction.ChangeLayout(LibraryLayout.LIST))
        yield()

        assertThat(viewModel.state.value.layout).isEqualTo(LibraryLayout.LIST)
        assertThat(settings.get().layout).isEqualTo(LibraryViewSettings.LAYOUT_LIST)
    }

    @Test
    fun a_stored_list_layout_is_read_when_the_library_opens() = runTest {
        settings.set(LibraryViewSettings.Default.copy(layout = LibraryViewSettings.LAYOUT_LIST))

        val viewModel = viewModel()
        yield()

        assertThat(viewModel.state.value.layout).isEqualTo(LibraryLayout.LIST)
    }

    @Test
    fun opening_a_folder_shows_its_subfolders_and_breadcrumb_and_its_own_documents() = runTest {
        val work = folders.create("Work", parent = null).getOrNull()!!
        val tax = folders.create("Tax", parent = work.id).getOrNull()!!
        row("Invoice", folder = tax.id)
        row("Loose")
        val viewModel = viewModel()

        viewModel.onAction(LibraryAction.OpenFolder(work.id))
        yield()
        assertThat(viewModel.state.value.subfolders.map { it.name }).containsExactly("Tax")
        assertThat(viewModel.state.value.documents).isEmpty()

        viewModel.onAction(LibraryAction.OpenFolder(tax.id))
        yield()
        assertThat(viewModel.state.value.breadcrumb.map { it.name }).containsExactly("Work", "Tax").inOrder()
        assertThat(viewModel.state.value.documents.map { it.title }).containsExactly("Invoice")
    }

    @Test
    fun a_tag_filter_reaches_every_folder_and_clearing_it_returns_to_the_folder_open() = runTest {
        val work = folders.create("Work", parent = null).getOrNull()!!
        val tax = tags.create("Tax").getOrNull()!!
        val tagged = row("Tagged", folder = null)
        val elsewhere = row("Elsewhere", folder = work.id)
        tags.assign(listOf(tagged, elsewhere), listOf(tax.id))
        val viewModel = viewModel()
        viewModel.onAction(LibraryAction.OpenFolder(work.id))
        yield()

        viewModel.onAction(LibraryAction.ChangeFilter(LibraryFilter(folder = work.id, tag = tax.id)))
        yield()
        assertThat(viewModel.state.value.filtering).isTrue()
        assertThat(viewModel.state.value.documents.map { it.title }).containsExactly("Elsewhere", "Tagged").inOrder()
        assertThat(viewModel.state.value.subfolders).isEmpty()

        viewModel.onAction(LibraryAction.ChangeFilter(LibraryFilter(folder = work.id)))
        yield()
        // Without a tag the list is the documents directly in the folder, so "Elsewhere" (in work, not in the root) is shown again.
        assertThat(viewModel.state.value.documents.map { it.title }).containsExactly("Elsewhere")
        assertThat(viewModel.state.value.folder).isEqualTo(work.id)
    }

    @Test
    fun the_grid_asks_for_more_rows_when_asked_and_stops_at_the_total() = runTest {
        repeat(130) { row("doc-%03d".format(it)) }
        val viewModel = viewModel()
        yield()
        assertThat(viewModel.state.value.documents).hasSize(120)
        assertThat(viewModel.state.value.hasMore).isTrue()

        viewModel.onAction(LibraryAction.LoadMore)
        yield()

        assertThat(viewModel.state.value.documents).hasSize(130)
        assertThat(viewModel.state.value.hasMore).isFalse()
    }

    @Test
    fun moving_the_selection_into_a_folder_has_one_undo_that_puts_each_back() = runTest {
        val target = folders.create("Target", parent = null).getOrNull()!!
        val other = folders.create("Other", parent = null).getOrNull()!!
        row("A", folder = null)
        row("B", folder = other.id)
        val viewModel = viewModel()
        viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("A")))
        viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("B")))
        yield()

        viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.MoveSelection))
        viewModel.onAction(LibraryAction.MoveSelection(target.id))
        yield()

        assertThat(store.documents.byId("A")?.folderId).isEqualTo(target.id.value)
        assertThat(store.documents.byId("B")?.folderId).isEqualTo(target.id.value)
        assertThat(viewModel.state.value.selected).isEmpty()
        assertThat(viewModel.state.value.sheet).isNull()
        val notice = viewModel.state.value.notice!!
        assertThat(notice.kind).isEqualTo(NoticeKind.MOVED)
        assertThat(notice.count).isEqualTo(2)
        assertThat(notice.undoable).isTrue()

        viewModel.onAction(LibraryAction.UndoNotice(notice.token))
        yield()

        assertThat(store.documents.byId("A")?.folderId).isNull()
        assertThat(store.documents.byId("B")?.folderId).isEqualTo(other.id.value)
    }

    @Test
    fun an_undo_for_a_notice_that_was_replaced_does_nothing() = runTest {
        val target = folders.create("Target", parent = null).getOrNull()!!
        row("A")
        row("B")
        val viewModel = viewModel()
        viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("A")))
        viewModel.onAction(LibraryAction.MoveSelection(target.id))
        yield()
        val first = viewModel.state.value.notice!!.token
        viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("B")))
        viewModel.onAction(LibraryAction.PinSelection(pinned = true))
        yield()

        viewModel.onAction(LibraryAction.UndoNotice(first))
        yield()

        assertThat(store.documents.byId("A")?.folderId).isEqualTo(target.id.value)
        assertThat(store.documents.byId("B")?.pinned).isTrue()
    }

    @Test
    fun tagging_the_selection_adds_only_the_tags_chosen_and_undo_takes_them_back() = runTest {
        val tax = tags.create("Tax").getOrNull()!!
        val home = tags.create("Home").getOrNull()!!
        row("A")
        row("B")
        val viewModel = viewModel()
        viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("A")))
        viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("B")))
        yield()

        viewModel.onAction(LibraryAction.TagSelection(add = listOf(tax.id), remove = emptyList()))
        yield()
        assertThat(tags.countsOf(listOf(DocumentId("A"), DocumentId("B")))).containsExactly(tax.id, 2)
        assertThat(viewModel.state.value.notice?.kind).isEqualTo(NoticeKind.TAGGED)

        viewModel.onAction(LibraryAction.UndoNotice(viewModel.state.value.notice!!.token))
        yield()
        assertThat(tags.countsOf(listOf(DocumentId("A"), DocumentId("B")))).isEmpty()
        assertThat(home.name).isEqualTo("Home")
    }

    @Test
    fun the_tag_picker_shows_how_many_of_the_selection_carry_each_tag() = runTest {
        val tax = tags.create("Tax").getOrNull()!!
        row("A")
        row("B")
        tags.assign(listOf(DocumentId("A")), listOf(tax.id))
        val viewModel = viewModel()
        viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("A")))
        viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("B")))
        yield()

        assertThat(viewModel.state.value.selectedTagCounts).containsExactly(tax.id, 1)
    }

    @Test
    fun pinning_the_selection_then_undo_unpins_it() = runTest {
        row("A")
        val viewModel = viewModel()
        viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("A")))
        yield()

        viewModel.onAction(LibraryAction.PinSelection(pinned = true))
        yield()
        assertThat(store.documents.byId("A")?.pinned).isTrue()
        assertThat(viewModel.state.value.notice?.kind).isEqualTo(NoticeKind.PINNED)

        viewModel.onAction(LibraryAction.UndoNotice(viewModel.state.value.notice!!.token))
        yield()
        assertThat(store.documents.byId("A")?.pinned).isFalse()
    }

    @Test
    fun colouring_the_selection_then_undo_puts_each_documents_own_colour_back() = runTest {
        row("A")
        row("B")
        store.seedDocument(app.openscanner.core.testing.doc(id = "C", title = "C", color = "PLUM"))
        val viewModel = viewModel()
        viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("A")))
        viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("C")))
        yield()

        viewModel.onAction(LibraryAction.ColorSelection(DocumentColor.SAGE))
        yield()
        assertThat(store.documents.byId("A")?.color).isEqualTo("SAGE")
        assertThat(store.documents.byId("C")?.color).isEqualTo("SAGE")
        assertThat(viewModel.state.value.notice?.kind).isEqualTo(NoticeKind.COLORED)

        viewModel.onAction(LibraryAction.UndoNotice(viewModel.state.value.notice!!.token))
        yield()
        assertThat(store.documents.byId("A")?.color).isNull()
        assertThat(store.documents.byId("C")?.color).isEqualTo("PLUM")
    }

    @Test
    fun the_text_filter_narrows_the_grid_to_documents_read_in_full_and_clearing_it_shows_every_document() = runTest {
        row("A")
        row("B")
        store.seedPage(
            PageEntity(
                id = "A-p0", documentId = "A", pageIndex = 0, originalPath = "/o", recipeJson = "{}", recipeVersion = 1,
                engineVersion = "t", renderPath = null, thumbPath = null, width = 1, height = 1, originalHash = "h",
            ),
        )
        store.ocrResults.upsert(OcrResultEntity("A-p0", "e", "1", "en", "/ocr/A.json", 0.9f, false, 1L))
        val viewModel = viewModel()

        viewModel.onAction(LibraryAction.ChangeFilter(LibraryFilter(ocr = OcrStatus.DONE)))
        yield()
        assertThat(viewModel.state.value.documents.map { it.id.value }).containsExactly("A")
        assertThat(viewModel.state.value.filter.ocr).isEqualTo(OcrStatus.DONE)
        assertThat(viewModel.state.value.filtering).isTrue()

        viewModel.onAction(LibraryAction.ChangeFilter(LibraryFilter.None))
        yield()
        assertThat(viewModel.state.value.documents.map { it.id.value }).containsExactly("A", "B")
    }

    @Test
    fun a_folder_moves_under_another_and_the_move_can_be_undone() = runTest {
        val work = folders.create("Work", parent = null).getOrNull()!!
        val receipts = folders.create("Receipts", parent = null).getOrNull()!!
        val viewModel = viewModel()
        viewModel.onAction(LibraryAction.MoveFolder(receipts.id, work.id))
        yield()

        assertThat(store.folders.all().single { it.name == "Receipts" }.parentId).isEqualTo(work.id.value)
        assertThat(viewModel.state.value.notice?.kind).isEqualTo(NoticeKind.FOLDER_MOVED)

        viewModel.onAction(LibraryAction.UndoNotice(viewModel.state.value.notice!!.token))
        yield()
        assertThat(store.folders.all().single { it.name == "Receipts" }.parentId).isNull()
    }

    @Test
    fun a_folder_cannot_move_into_itself_or_into_one_of_its_own_subfolders() = runTest {
        val work = folders.create("Work", parent = null).getOrNull()!!
        val inner = folders.create("Inner", parent = work.id).getOrNull()!!
        val viewModel = viewModel()

        viewModel.onAction(LibraryAction.MoveFolder(work.id, inner.id))
        yield()

        assertThat(store.folders.all().single { it.name == "Work" }.parentId).isNull()
        assertThat(viewModel.state.value.notice?.kind).isEqualTo(NoticeKind.FAILED)
        assertThat(viewModel.state.value.notice?.undoable).isFalse()
    }

    @Test
    fun a_folder_made_here_is_made_inside_the_folder_open() = runTest {
        val work = folders.create("Work", parent = null).getOrNull()!!
        val viewModel = viewModel()
        viewModel.onAction(LibraryAction.OpenFolder(work.id))
        viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.NewFolder))
        yield()

        viewModel.onAction(LibraryAction.CreateFolder("Receipts"))
        yield()

        assertThat(store.folders.all().single { it.name == "Receipts" }.parentId).isEqualTo(work.id.value)
        assertThat(viewModel.state.value.sheet).isNull()
    }

    @Test
    fun a_folder_name_already_taken_keeps_the_sheet_open_and_says_so() = runTest {
        folders.create("Work", parent = null)
        val viewModel = viewModel()
        viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.NewFolder))
        yield()

        viewModel.onAction(LibraryAction.CreateFolder("work"))
        yield()

        assertThat(viewModel.state.value.sheet).isEqualTo(LibrarySheet.NewFolder)
        assertThat(viewModel.state.value.notice?.kind).isEqualTo(NoticeKind.FAILED)
    }

    @Test
    fun deleting_the_folder_open_keeps_its_contents_one_level_up_and_undo_restores_it() = runTest {
        val work = folders.create("Work", parent = null).getOrNull()!!
        row("Invoice", folder = work.id)
        val viewModel = viewModel()
        viewModel.onAction(LibraryAction.OpenFolder(work.id))
        yield()

        viewModel.onAction(LibraryAction.DeleteFolder(work.id, FolderContents.KEEP))
        yield()

        assertThat(viewModel.state.value.folder).isNull()
        assertThat(store.documents.byId("Invoice")?.folderId).isNull()
        val notice = viewModel.state.value.notice!!
        assertThat(notice.kind).isEqualTo(NoticeKind.FOLDER_DELETED)

        viewModel.onAction(LibraryAction.UndoNotice(notice.token))
        yield()

        assertThat(store.folders.byId(work.id.value)).isNotNull()
        assertThat(store.documents.byId("Invoice")?.folderId).isEqualTo(work.id.value)
    }

    @Test
    fun deleting_a_tag_has_an_undo_that_gives_it_back() = runTest {
        val tax = tags.create("Tax").getOrNull()!!
        row("A")
        tags.assign(listOf(DocumentId("A")), listOf(tax.id))
        val viewModel = viewModel()

        viewModel.onAction(LibraryAction.DeleteTag(tax.id))
        yield()
        assertThat(store.tags.byId(tax.id.value)).isNull()

        viewModel.onAction(LibraryAction.UndoNotice(viewModel.state.value.notice!!.token))
        yield()
        assertThat(store.tags.byId(tax.id.value)?.name).isEqualTo("Tax")
        assertThat(tags.countsOf(listOf(DocumentId("A")))).containsExactly(tax.id, 1)
    }

    @Test
    fun a_new_tag_appears_in_the_list_the_filter_and_picker_draw_from() = runTest {
        val viewModel = viewModel()

        viewModel.onAction(LibraryAction.CreateTag("Receipts"))
        yield()

        assertThat(viewModel.state.value.tags.map { it.name }).containsExactly("Receipts")
    }

    @Test
    fun the_sheets_open_and_close_and_a_filter_change_clears_the_selection() = runTest {
        row("A")
        val viewModel = viewModel()
        viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("A")))
        yield()

        viewModel.onAction(LibraryAction.OpenSheet(LibrarySheet.Filter))
        assertThat(viewModel.state.value.sheet).isEqualTo(LibrarySheet.Filter)
        viewModel.onAction(LibraryAction.ChangeFilter(LibraryFilter(type = DocumentType.RECEIPT)))
        yield()

        assertThat(viewModel.state.value.selected).isEmpty()
        viewModel.onAction(LibraryAction.DismissSheet)
        assertThat(viewModel.state.value.sheet).isNull()
    }

    @Test
    fun trashing_a_chosen_card_takes_it_out_of_the_choice() = runTest {
        val a = document("A", 1)
        val b = document("B", 1)
        val viewModel = viewModel()

        viewModel.onAction(LibraryAction.ToggleSelected(a))
        viewModel.onAction(LibraryAction.ToggleSelected(b))
        viewModel.onAction(LibraryAction.TrashDocument(a))
        yield()

        assertThat(repository.document(a)!!.isTrashed).isTrue()
        assertThat(viewModel.state.value.selected).containsExactly(b)
    }

    @Test
    fun changing_the_sort_clears_the_choice_because_the_new_order_may_not_show_it() = runTest {
        row("beta", size = 10)
        row("Alpha", size = 30)
        val viewModel = viewModel()
        viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("beta")))
        yield()

        viewModel.onAction(LibraryAction.ChangeSort(LibrarySort(SortKey.SIZE, descending = true)))
        yield()

        assertThat(viewModel.state.value.selected).isEmpty()
        assertThat(viewModel.state.value.selecting).isFalse()
    }

    @Test
    fun a_tag_that_cannot_be_made_says_so_and_no_tag_appears() = runTest {
        val viewModel = viewModel()

        viewModel.onAction(LibraryAction.CreateTag("   "))
        yield()

        assertThat(viewModel.state.value.tags).isEmpty()
        assertThat(viewModel.state.value.notice?.kind).isEqualTo(NoticeKind.FAILED)
    }

    @Test
    fun an_empty_library_says_so_and_a_filter_that_matches_nothing_does_not() = runTest {
        val viewModel = viewModel()
        yield()
        assertThat(viewModel.state.value.isEmpty).isTrue()

        row("A")
        viewModel.onAction(LibraryAction.ChangeFilter(LibraryFilter(tag = TagId("none"))))
        yield()
        assertThat(viewModel.state.value.isEmpty).isFalse()
        assertThat(viewModel.state.value.filtering).isTrue()
    }

    @Test
    fun an_unknown_folder_cannot_be_moved_to_and_nothing_moves() = runTest {
        row("A")
        val viewModel = viewModel()
        viewModel.onAction(LibraryAction.ToggleSelected(DocumentId("A")))
        yield()

        viewModel.onAction(LibraryAction.MoveSelection(FolderId("nope")))
        yield()

        assertThat(store.documents.byId("A")?.folderId).isNull()
        assertThat(viewModel.state.value.notice?.kind).isEqualTo(NoticeKind.FAILED)
    }

    @Test
    fun the_listing_uses_the_stored_sort_key_on_open() = runTest {
        settings.set(LibraryViewSettings.Default.copy(sortKey = "PAGES", descending = false))
        val viewModel = viewModel()
        yield()

        assertThat(viewModel.state.value.sort).isEqualTo(LibrarySort(SortKey.PAGES, descending = false))
    }
}

/** A settings file whose every write fails with an error the settings store does not treat as an IO failure: a test's stand-in for a broken disk. */
private class BrokenDataStore<T>(initial: T) : androidx.datastore.core.DataStore<T> {
    private val value = kotlinx.coroutines.flow.MutableStateFlow(initial)
    override val data: kotlinx.coroutines.flow.Flow<T> get() = value

    override suspend fun updateData(transform: suspend (t: T) -> T): T = error("the settings file cannot be written")
}

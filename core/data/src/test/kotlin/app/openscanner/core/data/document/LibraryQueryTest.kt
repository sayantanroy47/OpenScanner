// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.document

import app.openscanner.core.database.DocumentTagEntity
import app.openscanner.core.database.OcrResultEntity
import app.openscanner.core.database.PageEntity
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.LibraryFilter
import app.openscanner.core.model.LibrarySort
import app.openscanner.core.model.OcrStatus
import app.openscanner.core.model.SortKey
import app.openscanner.core.model.TagId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.doc
import app.openscanner.core.testing.folder
import app.openscanner.core.testing.seed
import app.openscanner.core.testing.tag
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * M2 2.1, FR-LIB-003: what the library's list shows for a sort, a filter and a window of rows. The SQL these tests stand in for is in
 * `DocumentDao.observeLibrary*`; the fake applies the same rules in memory, and `DocumentDaoDeviceTest` checks the SQL on the device.
 */
class LibraryQueryTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, TestDispatchers(eager = true))
    }

    private val byName = LibrarySort(SortKey.NAME, descending = false)

    private suspend fun grid(filter: LibraryFilter = LibraryFilter.None, sort: LibrarySort = byName) =
        repository.observeLibraryWindow(sort, filter, limit = 1_000, offset = 0).first().map { it.title }

    @Test
    fun the_top_level_lists_the_documents_in_no_folder_only() = runTest {
        store.seed(
            folders = listOf(folder("f")),
            documents = listOf(doc("a", title = "Alpha"), doc("b", title = "Beta", folder = "f")),
        )

        assertThat(grid()).containsExactly("Alpha").inOrder()
    }

    @Test
    fun a_folder_lists_its_own_documents_and_not_those_in_subfolders() = runTest {
        store.seed(
            folders = listOf(folder("f"), folder("sub", parent = "f")),
            documents = listOf(doc("a", title = "Alpha", folder = "f"), doc("b", title = "Beta", folder = "sub")),
        )

        val listed = repository.observeLibraryWindow(byName, LibraryFilter(folder = FolderId("f")), 10, 0).first()

        assertThat(listed.map { it.title }).containsExactly("Alpha")
        assertThat(listed.single().folder).isEqualTo(FolderId("f"))
    }

    @Test
    fun a_tag_filter_reaches_every_folder_and_ignores_the_folder_it_was_chosen_in() = runTest {
        store.seed(
            folders = listOf(folder("f")),
            documents = listOf(
                doc("a", title = "Alpha"),
                doc("b", title = "Beta", folder = "f"),
                doc("c", title = "Gamma", folder = "f"),
            ),
            tags = listOf(tag("t", "Tax")),
        )
        store.tags.link(listOf(DocumentTagEntity("a", "t")))
        store.tags.link(listOf(DocumentTagEntity("b", "t")))

        val filter = LibraryFilter(folder = FolderId("f"), tag = TagId("t"))

        assertThat(grid(filter)).containsExactly("Alpha", "Beta").inOrder()
    }

    @Test
    fun colour_and_type_narrow_the_list_together() = runTest {
        store.seed(
            documents = listOf(
                doc("a", title = "Alpha", color = "SAGE", docType = "receipt"),
                doc("b", title = "Beta", color = "SAGE", docType = "document"),
                doc("c", title = "Gamma", color = "PLUM", docType = "receipt"),
            ),
        )

        assertThat(grid(LibraryFilter(color = DocumentColor.SAGE))).containsExactly("Alpha", "Beta").inOrder()
        assertThat(grid(LibraryFilter(type = DocumentType.RECEIPT))).containsExactly("Alpha", "Gamma").inOrder()
        assertThat(grid(LibraryFilter(color = DocumentColor.SAGE, type = DocumentType.RECEIPT))).containsExactly("Alpha")
    }

    @Test
    fun a_pinned_document_is_in_the_pinned_row_and_not_in_the_grid() = runTest {
        store.seed(documents = listOf(doc("a", title = "Alpha", pinned = true), doc("b", title = "Beta")))

        val pinned = repository.observeLibraryPinned(byName, LibraryFilter.None).first()
        val windowed = grid()
        val count = repository.observeLibraryCount(LibraryFilter.None).first()

        assertThat(pinned.map { it.title }).containsExactly("Alpha")
        assertThat(windowed).containsExactly("Beta")
        assertThat(count).isEqualTo(1)
    }

    @Test
    fun trashed_documents_and_drafts_are_never_listed() = runTest {
        store.seed(
            documents = listOf(
                doc("live", title = "Live"),
                doc("trash", title = "Trash", trashedAt = 9L),
                doc("draft", title = "Draft", isDraft = true),
                doc("pinnedTrash", title = "Old", pinned = true, trashedAt = 9L),
            ),
        )

        assertThat(grid()).containsExactly("Live")
        assertThat(repository.observeLibraryPinned(byName, LibraryFilter.None).first()).isEmpty()
    }

    @Test
    fun names_sort_without_regard_to_case() = runTest {
        store.seed(
            documents = listOf(doc("a", title = "beta"), doc("b", title = "Alpha"), doc("c", title = "gamma")),
        )

        val ascending = grid(sort = LibrarySort(SortKey.NAME, descending = false))
        val descending = grid(sort = LibrarySort(SortKey.NAME, descending = true))

        assertThat(ascending).containsExactly("Alpha", "beta", "gamma").inOrder()
        assertThat(descending).containsExactly("gamma", "beta", "Alpha").inOrder()
    }

    @Test
    fun names_sort_by_letter_whatever_the_accent_and_numbers_by_value() = runTest {
        // A14b-006: COLLATE NOCASE put "Éclair" after "Zebra" and "Scan 10" before "Scan 2".
        store.seed(
            documents = listOf(
                doc("a", title = "Zebra"),
                doc("b", title = "Éclair"),
                doc("c", title = "Scan 10"),
                doc("d", title = "Scan 2"),
            ),
        )

        val ascending = grid(sort = LibrarySort(SortKey.NAME, descending = false))

        assertThat(ascending).containsExactly("Éclair", "Scan 2", "Scan 10", "Zebra").inOrder()
    }

    @Test
    fun size_and_pages_sort_in_either_direction() = runTest {
        store.seed(
            documents = listOf(
                doc("a", title = "A", sizeBytes = 30, pageCount = 1),
                doc("b", title = "B", sizeBytes = 10, pageCount = 3),
                doc("c", title = "C", sizeBytes = 20, pageCount = 2),
            ),
        )

        assertThat(grid(sort = LibrarySort(SortKey.SIZE, descending = true))).containsExactly("A", "C", "B").inOrder()
        assertThat(grid(sort = LibrarySort(SortKey.PAGES, descending = false))).containsExactly("A", "C", "B").inOrder()
    }

    @Test
    fun the_default_order_is_the_most_recently_changed_first() = runTest {
        store.seed(
            documents = listOf(
                doc("a", title = "Old", updatedAt = 1L),
                doc("b", title = "New", updatedAt = 3L),
                doc("c", title = "Middle", updatedAt = 2L),
            ),
        )

        assertThat(grid(sort = LibrarySort())).containsExactly("New", "Middle", "Old").inOrder()
    }

    @Test
    fun a_window_is_a_slice_and_the_count_is_the_whole() = runTest {
        store.seed(documents = (1..5).map { doc("d$it", title = "T$it") })

        val slice = repository.observeLibraryWindow(byName, LibraryFilter.None, limit = 2, offset = 2).first()
        val count = repository.observeLibraryCount(LibraryFilter.None).first()

        assertThat(slice.map { it.title }).containsExactly("T3", "T4").inOrder()
        assertThat(count).isEqualTo(5)
    }

    @Test
    fun an_organising_write_keeps_the_content_stamp() = runTest {
        store.seed(documents = listOf(doc("a", title = "Alpha", updatedAt = 42L)), folders = listOf(folder("f")))

        repository.moveToFolder(listOf(DocumentId("a")), FolderId("f"))
        repository.setPinnedAll(listOf(DocumentId("a")), pinned = true)

        assertThat(repository.document(DocumentId("a"))?.updatedAt?.toEpochMilliseconds()).isEqualTo(42L)
        assertThat(repository.document(DocumentId("a"))?.folder).isEqualTo(FolderId("f"))
    }

    @Test
    fun a_search_scope_is_the_documents_in_the_folders_and_with_the_tag() = runTest {
        store.seed(
            folders = listOf(folder("f"), folder("g")),
            documents = listOf(
                doc("a", folder = "f"),
                doc("b", folder = "g"),
                doc("c", folder = "f"),
            ),
            tags = listOf(tag("t", "Tax")),
        )
        store.tags.link(listOf(DocumentTagEntity("c", "t")))

        assertThat(repository.documentIdsIn(listOf(FolderId("f")), tag = null).map { it.value })
            .containsExactly("a", "c")
        assertThat(repository.documentIdsIn(listOf(FolderId("f")), TagId("t")).map { it.value }).containsExactly("c")
        assertThat(repository.documentIdsIn(null, TagId("t")).map { it.value }).containsExactly("c")
        assertThat(repository.documentIdsIn(emptyList(), tag = null)).isEmpty()
    }

    /** One page of [documentId]; [read] puts an OCR record on it, as the recogniser does once the page's text is read. */
    private suspend fun page(documentId: String, index: Int, read: Boolean) {
        val pageId = "$documentId-p$index"
        store.seedPage(
            PageEntity(
                id = pageId,
                documentId = documentId,
                pageIndex = index,
                originalPath = "/o/$pageId.jpg",
                recipeJson = "{}",
                recipeVersion = 1,
                engineVersion = "t",
                renderPath = null,
                thumbPath = null,
                width = 1,
                height = 1,
                originalHash = "h",
            ),
        )
        if (read) store.ocrResults.upsert(OcrResultEntity(pageId, "e", "1", "en", "/ocr/$pageId.json", 0.9f, false, 1L))
    }

    /**
     * Five documents in every state the OCR filter tells apart: fully read; queued with nothing read; running with half read;
     * failed with nothing read; finished by the pipeline but never read (no recogniser); and one with no pages at all.
     */
    private suspend fun seedOcrStates() {
        store.seed(
            documents = listOf(
                doc("read", title = "Read", processingState = "IDLE", pageCount = 1),
                doc("queued", title = "Queued", processingState = "QUEUED", pageCount = 1),
                doc("half", title = "Half", processingState = "PROCESSING", pageCount = 2),
                doc("failed", title = "Failed", processingState = "FAILED", pageCount = 1),
                doc("unreadable", title = "Unreadable", processingState = "DONE", pageCount = 1),
                doc("empty", title = "Empty", processingState = "IDLE", pageCount = 0),
            ),
        )
        page("read", 0, read = true)
        page("queued", 0, read = false)
        page("half", 0, read = true)
        page("half", 1, read = false)
        page("failed", 0, read = false)
        page("unreadable", 0, read = false)
    }

    @Test
    fun the_read_filter_lists_only_documents_whose_every_page_has_its_text() = runTest {
        seedOcrStates()

        assertThat(grid(LibraryFilter(ocr = OcrStatus.DONE))).containsExactly("Read").inOrder()
    }

    @Test
    fun the_reading_filter_lists_unfinished_documents_the_pipeline_is_working_on() = runTest {
        seedOcrStates()

        assertThat(grid(LibraryFilter(ocr = OcrStatus.PENDING))).containsExactly("Half", "Queued").inOrder()
    }

    @Test
    fun the_not_read_filter_lists_what_nothing_is_reading_and_has_no_full_text() = runTest {
        seedOcrStates()

        // A document with no pages is never "read", and nothing is reading it, so it is not read either.
        assertThat(grid(LibraryFilter(ocr = OcrStatus.NONE))).containsExactly("Empty", "Failed", "Unreadable").inOrder()
    }

    @Test
    fun the_ocr_filter_reaches_every_folder_and_clearing_it_returns_to_the_top_level() = runTest {
        store.seed(folders = listOf(folder("f")))
        store.seedDocument(doc("inside", title = "Inside", folder = "f", pageCount = 1, processingState = "IDLE"))
        page("inside", 0, read = true)
        store.seedDocument(doc("outside", title = "Outside", pageCount = 1, processingState = "FAILED"))
        page("outside", 0, read = false)

        assertThat(grid(LibraryFilter(ocr = OcrStatus.DONE))).containsExactly("Inside")
        assertThat(grid(LibraryFilter(ocr = OcrStatus.NONE))).containsExactly("Outside")
        // With no filter the grid is the top level again, so the document in folder "f" is not listed (see the first test).
        assertThat(grid(LibraryFilter.None)).containsExactly("Outside")
    }

    @Test
    fun the_ocr_filter_counts_as_a_narrowing_choice() = runTest {
        assertThat(LibraryFilter(ocr = OcrStatus.DONE).isFiltering).isTrue()
        assertThat(LibraryFilter.None.isFiltering).isFalse()
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.document

import app.openscanner.core.database.DocumentTagEntity
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.LibraryFilter
import app.openscanner.core.model.LibrarySort
import app.openscanner.core.model.SortKey
import app.openscanner.core.model.TagId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.TemporaryFileStoreRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.TimeBudget
import app.openscanner.core.testing.doc
import app.openscanner.core.testing.folder
import app.openscanner.core.testing.seed
import app.openscanner.core.testing.tag
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * M2 2.1's performance budget: a 1,000-document library stays fluid. The library asks for one window of rows at a time, so the test
 * checks what the screen would ask for: the first window, the windows as the person scrolls, and the filtered and counted queries
 * behind them.
 *
 * The host run reads the in-memory fake, so it measures the repository's own work and the rules it applies, not SQLite. The real
 * statements are timed on the device by `DocumentDaoDeviceTest.library_queries_fit_the_budget_on_a_thousand_documents`.
 */
class LibraryPerformanceTest {
    @get:Rule
    val temp = TemporaryFileStoreRule()

    private val store = FakeDocumentStore()
    private val repository by lazy {
        DocumentRepository(store.documents, store.pages, store.versions, temp.store, TestDispatchers(eager = true))
    }

    private val sort = LibrarySort(SortKey.MODIFIED, descending = true)

    /**
     * With no filter the grid is the top level: every third document (i % 3 == 0) has no folder, and four of those are pinned
     * (i % 291 == 0), so 334 - 4 = 330 unpinned documents are listed. The other 666 sit in folders, which the folder view reaches.
     */
    private val topLevelUnpinned = 330

    /** The budget for one query, in milliseconds. Generous for a host run of an in-memory table; the device lane holds the tight one. */
    private val queryBudgetMs = TimeBudget.millis(250L)

    private suspend fun seedThousand() {
        val folders = (0 until 20).map { folder("f$it", name = "Folder $it") }
        val tags = (0 until 10).map { tag("t$it", name = "Tag $it") }
        val documents = (0 until 1_000).map { i ->
            doc(
                id = "d$i",
                title = "Document ${(i * 37) % 1_000}",
                folder = if (i % 3 == 0) null else "f${i % 20}",
                pinned = i % 97 == 0,
                color = if (i % 5 == 0) "SAGE" else null,
                updatedAt = (i * 7919 % 1_000).toLong(),
                sizeBytes = (i * 31 % 5_000).toLong(),
                pageCount = i % 12,
                docType = if (i % 4 == 0) "receipt" else "document",
            )
        }
        store.seed(documents = documents, folders = folders, tags = tags)
        // Each document carries two tags, spread so every tag is on about two hundred documents.
        store.tags.link(
            documents.flatMap { d ->
                val i = d.id.drop(1).toInt()
                listOf(DocumentTagEntity(d.id, "t${i % 10}"), DocumentTagEntity(d.id, "t${(i / 10) % 10}"))
            }.distinct(),
        )
    }

    /** Runs [query], and fails if it took longer than the budget. Returns what it returned. */
    private suspend fun <T> timed(label: String, query: suspend () -> T): T {
        val started = System.nanoTime()
        val result = query()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertWithMessage("$label took $elapsedMs ms, over the $queryBudgetMs ms budget")
            .that(elapsedMs <= queryBudgetMs)
            .isTrue()
        return result
    }

    @Test
    fun the_first_window_and_its_count_come_back_within_the_budget() = runTest {
        seedThousand()

        val window = timed("first window") {
            repository.observeLibraryWindow(sort, LibraryFilter.None, limit = 120, offset = 0).first()
        }
        val count = timed("count") { repository.observeLibraryCount(LibraryFilter.None).first() }

        assertThat(window).hasSize(120)
        assertThat(count).isEqualTo(topLevelUnpinned)
    }

    @Test
    fun scrolling_to_the_end_loads_windows_that_grow_and_never_the_whole_library_at_once() = runTest {
        seedThousand()

        var limit = 120
        var loaded = 0
        while (true) {
            val window = timed("window of $limit") {
                repository.observeLibraryWindow(sort, LibraryFilter.None, limit = limit, offset = 0).first()
            }
            loaded = window.size
            if (window.size < limit) break
            limit += 120
        }

        assertThat(loaded).isEqualTo(topLevelUnpinned)
    }

    @Test
    fun every_sort_key_in_both_directions_comes_back_within_the_budget() = runTest {
        seedThousand()

        for (key in SortKey.entries) {
            for (descending in listOf(true, false)) {
                val window = timed("$key $descending") {
                    repository.observeLibraryWindow(LibrarySort(key, descending), LibraryFilter.None, 120, 0).first()
                }
                assertThat(window).hasSize(120)
            }
        }
    }

    @Test
    fun the_filtered_queries_come_back_within_the_budget() = runTest {
        seedThousand()

        val byTag = timed("tag filter") {
            repository.observeLibraryWindow(sort, LibraryFilter(tag = TagId("t3")), 120, 0).first()
        }
        val byType = timed("type filter") {
            repository.observeLibraryWindow(sort, LibraryFilter(type = DocumentType.RECEIPT), 120, 0).first()
        }
        val folderView = timed("folder view") {
            repository.observeLibraryWindow(sort, LibraryFilter(folder = FolderId("f4")), 120, 0).first()
        }
        val pinned = timed("pinned") { repository.observeLibraryPinned(sort, LibraryFilter.None).first() }

        assertThat(byTag).isNotEmpty()
        assertThat(byType).isNotEmpty()
        assertThat(folderView).isNotEmpty()
        assertThat(pinned.size).isEqualTo(4)
    }

    @Test
    fun a_search_scope_on_a_thousand_documents_comes_back_within_the_budget() = runTest {
        seedThousand()

        val scope = timed("scope") {
            repository.documentIdsIn(listOf(FolderId("f1"), FolderId("f2")), TagId("t1"))
        }

        assertThat(scope).isNotEmpty()
    }
}

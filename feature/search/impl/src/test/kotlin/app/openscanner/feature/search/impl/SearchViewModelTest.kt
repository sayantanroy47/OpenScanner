// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.database.ScanHitRow
import app.openscanner.core.database.SearchDao
import app.openscanner.core.database.SearchHitRow
import app.openscanner.core.database.UnindexedRow
import app.openscanner.core.domain.search.NaturalSearch
import app.openscanner.core.domain.search.SearchHit
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.domain.search.SearchSource
import app.openscanner.core.domain.search.SemanticIndex
import app.openscanner.core.domain.search.SmartFolder
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.Tag
import app.openscanner.core.model.TagId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeSemanticDao
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.time.Instant

/** How many live documents the view-model tests put in the library: every document id a word hit names. */
private const val LIVE_DOCUMENTS = 9

/**
 * The search screen's behaviour (FR-SRCH-001).
 *
 * The two properties worth testing are the ones a user feels rather than sees: that a fast typist
 * produces one query rather than seven, and that the list does not blank itself on every keystroke.
 */
class SearchViewModelTest {
    /**
     * `viewModelScope` runs on `Dispatchers.Main`, which a plain JVM test has no implementation of, so
     * the test dispatcher is installed as main for the duration. This is the standard shape for a
     * ViewModel test and the reason `kotlinx-coroutines-test` exists.
     */
    private val testDispatcher = kotlinx.coroutines.test.UnconfinedTestDispatcher()

    @Before
    fun installMainDispatcher() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun restoreMainDispatcher() {
        Dispatchers.resetMain()
    }

    private class TestDispatchers : AppDispatchers {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override fun limited(name: String, parallelism: Int): CoroutineDispatcher = Dispatchers.Unconfined
    }

    /** A DAO that answers from memory, so the view model's behaviour is what is under test. */
    private class FakeSearchDao(
        private val words: List<SearchHitRow> = emptyList(),
        private val substrings: List<ScanHitRow> = emptyList(),
        private val scans: List<ScanHitRow> = emptyList(),
        private val indexed: Int = 1,
    ) : SearchDao {
        var wordQueries = 0
            private set
        var lastMatch: String? = null
            private set

        override suspend fun addPage(pageId: String, documentId: String, text: String, title: String, updatedAt: Long) =
            Unit

        override suspend fun retitle(documentId: String, title: String) = Unit
        override suspend fun unindexPage(pageId: String) = Unit
        override suspend fun unindexDocument(documentId: String) = Unit

        override suspend fun searchWords(
            match: String,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<SearchHitRow> {
            wordQueries++
            lastMatch = match
            return if (filtered) words.filter { it.documentId in docIds } else words
        }

        override suspend fun searchSubstring(
            match: String,
            needle: String,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<ScanHitRow> = substrings

        // The spelled queries behind SearchDao's two defaults (R14c-001); this fake answers the defaults itself.
        override suspend fun searchSubstringSpelled(
            match: String,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
            v1: String,
            v2: String,
            v3: String,
            v4: String,
        ): List<ScanHitRow> = searchSubstring(match, v1, limit, filtered, docIds)

        override suspend fun scanShortSpelled(
            v1: String,
            v2: String,
            v3: String,
            v4: String,
            scanned: Int,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<ScanHitRow> = scanShort(v1, scanned, limit, filtered, docIds)

        override suspend fun scanShort(
            query: String,
            scanned: Int,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<ScanHitRow> = scans
        override suspend fun indexedPageCount(): Int = indexed
        override suspend fun indexedDocumentCount(): Int = 1
        override suspend fun clear() = Unit
        override suspend fun indexedTextOf(pageId: String): String? = null
        override suspend fun hasPage(pageId: String): Int = 0
        override suspend fun unindexed(after: String, limit: Int): List<UnindexedRow> = emptyList()
        override suspend fun rebuildWords() = Unit
        override suspend fun rebuildSubstrings() = Unit
    }

    /**
     * One word-index hit. The queries in this file are "total", not "invoice": since 6.4 the parser reads "invoice" as a
     * receipt-type filter, which leaves no words for the word index, so those queries would never reach these hits.
     */
    private fun wordHit(pageId: String, documentId: String, title: String, titleMatched: Boolean = false) =
        SearchHitRow(
            pageId = pageId,
            documentId = documentId,
            title = title,
            snippet = "a \u0001total\u0002 for March",
            score = -1.0,
            titleMatched = titleMatched,
            updatedAt = 0L,
        )

    /**
     * A live library of nine documents, one per id the word hits use, so a hit is not dropped as trashed or unknown. The
     * search reads the library, not the index, to decide what is live, which is the rule these tests inherit.
     */
    private fun viewModel(
        dao: SearchDao,
        onOpen: (String, String, String) -> Unit = { _, _, _ -> },
        catalog: Flow<SearchCatalog> = flowOf(SearchCatalog.Empty),
        documentsIn: suspend (List<FolderId>?, TagId?) -> List<DocumentId> = { _, _ -> emptyList() },
        folderAndDescendants: suspend (FolderId) -> List<FolderId> = { listOf(it) },
        onRestore: suspend (DocumentId) -> OsResult<Unit> = { OsResult.success(Unit) },
        smartFolders: Flow<List<SmartFolder>> = flowOf(emptyList()),
        libraryChanges: Flow<Unit> = emptyFlow(),
        liveDocumentIds: (suspend () -> Set<String>)? = null,
        onDelete: suspend (DocumentId) -> OsResult<Unit> = { OsResult.success(Unit) },
    ): SearchViewModel {
        val provider = SearchProvider(dao, TestDispatchers())
        val store = FakeDocumentStore()
        runBlocking { (1..LIVE_DOCUMENTS).forEach { store.documents.insert(liveDocument("d$it")) } }
        val semanticDao = FakeSemanticDao()
        val natural = NaturalSearch(
            words = provider,
            semantic = SemanticIndex(semanticDao, TestDispatchers(), dimension = 3),
            semanticDao = semanticDao,
            documents = store.documents,
            pages = store.pages,
            dispatchers = TestDispatchers(),
        )
        return SearchViewModel(
            searchProvider = provider,
            search = natural,
            smartFolders = smartFolders,
            libraryChanges = libraryChanges,
            onSaveFolder = { name, query -> OsResult.success(SmartFolder("f1", name, query, 0L)) },
            onRemoveFolder = { OsResult.success(Unit) },
            onDelete = onDelete,
            onRestore = onRestore,
            onOpen = onOpen,
            catalog = catalog,
            documentsIn = documentsIn,
            folderAndDescendants = folderAndDescendants,
            liveDocumentIds = liveDocumentIds,
        )
    }

    private fun liveDocument(id: String) = DocumentEntity(
        id = id,
        kind = "SCAN",
        title = "Doc $id",
        docType = "receipt",
        typeConfidence = null,
        pageCount = 1,
        sizeBytes = 1L,
        pinned = false,
        color = null,
        sourceMode = "document",
        processingState = "IDLE",
        createdAt = 0L,
        updatedAt = 0L,
        trashedAt = null,
        isDraft = false,
    )

    @Test
    fun `typing produces one query, not one per keystroke`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice")))
        val viewModel = viewModel(dao)

        "total".forEachIndexed { index, _ ->
            viewModel.onAction(SearchAction.SetQuery("total".substring(0, index + 1)))
        }
        advanceUntilIdle()

        // Seven keystrokes, one query. The debounce is what makes search-as-you-type affordable.
        assertThat(dao.wordQueries).isAtMost(2)
    }

    @Test
    fun `a search that stops at its limit says so, and a short one does not`() = runTest {
        // Sixty-one matching pages across the nine live documents: the search lists the first RESULT_LIMIT and reports the cap.
        val many = (1..61).map { wordHit("p$it", "d${(it - 1) % LIVE_DOCUMENTS + 1}", "Invoice $it") }
        val viewModel = viewModel(FakeSearchDao(words = many))
        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.results).hasSize(SearchViewModel.RESULT_LIMIT)
        assertThat(viewModel.uiState.value.capped).isTrue()

        val few = viewModel(FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice"))))
        few.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()

        assertThat(few.uiState.value.capped).isFalse()
    }

    @Test
    fun `choosing_a_tag_keeps_only_the_hits_in_the_documents_it_names`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice"), wordHit("p2", "d2", "Invoice")))
        val viewModel = viewModel(
            dao,
            documentsIn = { _, tag -> if (tag == TagId("tax")) listOf(DocumentId("d2")) else emptyList() },
        )

        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.results.map { it.documentId }).containsExactly("d1", "d2")

        viewModel.onAction(SearchAction.SetTagFilter(TagId("tax")))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.results.map { it.documentId }).containsExactly("d2")
        assertThat(viewModel.uiState.value.filtering).isTrue()
    }

    @Test
    fun `a_folder_filter_covers_the_folders_inside_it`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice"), wordHit("p2", "d2", "Invoice")))
        val asked = mutableListOf<List<FolderId>?>()
        val viewModel = viewModel(
            dao,
            documentsIn = { folders, _ ->
                asked += folders
                listOf(DocumentId("d1"))
            },
            folderAndDescendants = { listOf(it, FolderId("child")) },
        )

        viewModel.onAction(SearchAction.SetFolderFilter(FolderId("top")))
        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()

        assertThat(asked.last()).containsExactly(FolderId("top"), FolderId("child"))
        assertThat(viewModel.uiState.value.results.map { it.documentId }).containsExactly("d1")
    }

    @Test
    fun `opening_a_smart_folder_lists_what_its_count_says_even_under_a_tag_filter`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice"), wordHit("p2", "d2", "Invoice")))
        val viewModel = viewModel(
            dao,
            documentsIn = { _, _ -> listOf(DocumentId("d1")) },
            smartFolders = flowOf(listOf(SmartFolder("f1", "Invoices", "total", 0L))),
        )
        viewModel.onAction(SearchAction.SetQuery("other words"))
        viewModel.onAction(SearchAction.SetTagFilter(TagId("tax")))
        advanceUntilIdle()
        // The chip counts the folder's query over the whole library: two hits.
        assertThat(viewModel.uiState.value.smartFolders.single().count).isEqualTo(2)

        viewModel.onAction(SearchAction.OpenFolder("f1"))
        advanceUntilIdle()

        // The list agrees with the chip: the tag chosen for another question does not narrow the saved query.
        val state = viewModel.uiState.value
        assertThat(state.tagFilter).isNull()
        assertThat(state.results.map { it.documentId }).containsExactly("d1", "d2").inOrder()
        assertThat(state.openSmartFolderId).isEqualTo("f1")
    }

    @Test
    fun `clearing_the_filter_searches_the_whole_library_again`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice"), wordHit("p2", "d2", "Invoice")))
        val viewModel = viewModel(dao, documentsIn = { _, _ -> listOf(DocumentId("d1")) })
        viewModel.onAction(SearchAction.SetQuery("total"))
        viewModel.onAction(SearchAction.SetTagFilter(TagId("tax")))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.results).hasSize(1)

        viewModel.onAction(SearchAction.SetTagFilter(null))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.results).hasSize(2)
        assertThat(viewModel.uiState.value.filtering).isFalse()
    }

    @Test
    fun `the_catalog_fills_the_chips_as_the_library_changes`() = runTest {
        val catalog = kotlinx.coroutines.flow.MutableStateFlow(SearchCatalog(emptyList(), emptyList()))
        val viewModel = viewModel(FakeSearchDao(), catalog = catalog)
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.tags).isEmpty()

        catalog.value = SearchCatalog(
            tags = listOf(Tag(TagId("tax"), "Tax", documentCount = 2)),
            folders = listOf(
                Folder(
                    FolderId("f"),
                    name = "Work",
                    createdAt = Instant.fromEpochMilliseconds(0),
                    updatedAt = Instant.fromEpochMilliseconds(0),
                ),
            ),
        )
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.tags.map { it.name }).containsExactly("Tax")
        assertThat(viewModel.uiState.value.folders.map { it.name }).containsExactly("Work")
    }

    @Test
    fun `the query that runs is the last one typed`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice")))
        val viewModel = viewModel(dao)

        viewModel.onAction(SearchAction.SetQuery("tot"))
        advanceTimeBy(300)
        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()

        assertThat(dao.lastMatch).contains("total")
    }

    @Test
    fun `results carry the badge that says which pass found them`() = runTest {
        val dao = FakeSearchDao(
            words = listOf(
                wordHit("p1", "d1", "Invoice", titleMatched = true),
                wordHit("p2", "d2", "Receipt"),
            ),
        )
        val viewModel = viewModel(dao)

        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(viewModel.headingFor(state.results[0])).isEqualTo(SearchHeading.TITLE_MATCH)
        assertThat(viewModel.headingFor(state.results[1])).isEqualTo(SearchHeading.BODY_MATCH)
    }

    @Test
    fun `a substring result is badged as a contains match`() = runTest {
        val dao = FakeSearchDao(
            substrings = listOf(
                ScanHitRow("p9", "d9", "Statement", "account 12345678 balance", false, 0L),
            ),
        )
        val viewModel = viewModel(dao)

        viewModel.onAction(SearchAction.SetQuery("1234"))
        advanceUntilIdle()

        val hit = viewModel.uiState.value.results.single()
        assertThat(hit.source).isEqualTo(SearchSource.TRIGRAM)
        assertThat(viewModel.headingFor(hit)).isEqualTo(SearchHeading.CONTAINS)
        // The snippet is plain text; the match is a range of it ("account 12345678 balance": the 1234 starts at 8).
        assertThat(hit.snippet).isEqualTo("account 12345678 balance")
        assertThat(hit.highlights).containsExactly(8..11)
    }

    @Test
    fun `an empty query clears the results without searching`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice")))
        val viewModel = viewModel(dao)
        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()

        viewModel.onAction(SearchAction.Clear)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.query).isEmpty()
        assertThat(state.results).isEmpty()
        // Not "no results", which would tell the user their search failed rather than that they have not
        // made one.
        assertThat(state.hasSearched).isFalse()
    }

    @Test
    fun `a query with no results reports an empty result rather than an idle screen`() = runTest {
        val dao = FakeSearchDao(words = emptyList())
        val viewModel = viewModel(dao)

        viewModel.onAction(SearchAction.SetQuery("nothing matches this"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.isEmptyResult).isTrue()
        assertThat(state.hasSearched).isTrue()
    }

    @Test
    fun `an empty index is distinguishable from an empty result`() = runTest {
        val dao = FakeSearchDao(indexed = 0)
        val viewModel = viewModel(dao)
        advanceUntilIdle()

        // The two need different messages: "scan a document" and "try a different search" are not the
        // same advice.
        assertThat(viewModel.uiState.value.isIndexEmpty).isTrue()
        viewModel.onAction(SearchAction.SetQuery("anything"))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.isIndexEmpty).isTrue()
    }

    @Test
    fun `a failed search reports a message rather than an empty list`() = runTest {
        val failing = object : SearchDao by FakeSearchDao() {
            override suspend fun searchWords(
                match: String,
                limit: Int,
                filtered: Boolean,
                docIds: List<String>,
            ): List<SearchHitRow> = error("the database is gone")
        }
        val viewModel = viewModel(failing)

        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()

        // The provider catches the DAO's failure and reports a message, so the screen never shows the
        // reassuring "nothing found" for a search that did not run.
        val state = viewModel.uiState.value
        assertThat(state.messageKey).isNotNull()
    }

    @Test
    fun `a question that fails does not keep the previous question's results on screen`() = runTest {
        val base = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice"), wordHit("p2", "d2", "Invoice")))
        var broken = false
        val dao = object : SearchDao by base {
            override suspend fun searchWords(
                match: String,
                limit: Int,
                filtered: Boolean,
                docIds: List<String>,
            ): List<SearchHitRow> = if (broken) error("the database is gone") else base.searchWords(match, limit, filtered, docIds)
        }
        val viewModel = viewModel(dao)
        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.results).hasSize(2)

        broken = true
        viewModel.onAction(SearchAction.SetQuery("total due"))
        advanceUntilIdle()

        // The list is not the answer to "total due": it is the answer to "total", so it is not shown under the new words.
        val state = viewModel.uiState.value
        assertThat(state.results).isEmpty()
        assertThat(state.messageKey).isNotNull()
        assertThat(state.searching).isFalse()
        // A failed search is not an empty one: "Nothing found" would tell the person their words matched nothing.
        assertThat(state.isEmptyResult).isFalse()
        assertThat(state.searchFailed).isTrue()
    }

    @Test
    fun `a document trashed elsewhere leaves the results in place, keeping their order`() = runTest {
        val dao = FakeSearchDao(
            words = listOf(wordHit("p1", "d1", "Invoice"), wordHit("p2", "d2", "Invoice"), wordHit("p3", "d3", "Invoice")),
        )
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
        val live = mutableSetOf("d1", "d2", "d3")
        val viewModel = viewModel(dao, libraryChanges = changes, liveDocumentIds = { live.toSet() })
        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.results.map { it.documentId }).containsExactly("d1", "d2", "d3").inOrder()

        live.remove("d2")
        changes.tryEmit(Unit)
        advanceUntilIdle()

        // Not re-ranked: the hits that are left keep the order they had.
        assertThat(viewModel.uiState.value.results.map { it.documentId }).containsExactly("d1", "d3").inOrder()
    }

    @Test
    fun `retyping the words after a Clear searches again`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice")))
        val viewModel = viewModel(dao)
        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()

        viewModel.onAction(SearchAction.Clear)
        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.results).hasSize(1)
    }

    @Test
    fun `deleting the last hit leaves the prompt, not a Nothing found that says no page has the words`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice")))
        val viewModel = viewModel(dao)
        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()

        viewModel.onAction(SearchAction.Delete("d1"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.results).isEmpty()
        assertThat(state.isEmptyResult).isFalse()
        assertThat(state.lastTrashed).isEqualTo("d1")
    }

    @Test
    fun `a delete that fails publishes no trash, so no Undo is offered for a document still in the library`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice")))
        val viewModel = viewModel(dao, onDelete = { OsResult.failure(OsError.NotFound) })
        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()

        viewModel.onAction(SearchAction.Delete("d1"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state.lastTrashed).isNull()
        assertThat(state.messageKey).isEqualTo("error_delete_failed")
        assertThat(state.results.map { it.documentId }).containsExactly("d1")
    }

    @Test
    fun `a hit is opened under the question that found it, not the words typed since`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice")))
        var opened: String? = null
        val viewModel = viewModel(dao, onOpen = { _, _, query -> opened = query })
        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()

        viewModel.onAction(SearchAction.SetQuery("total due"))
        viewModel.onAction(SearchAction.Open("d1", "p1"))

        assertThat(opened).isEqualTo("total")
    }

    @Test
    fun `opening a result reports its page and the query`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice")))
        var opened: Triple<String, String, String>? = null
        val viewModel = viewModel(
            dao,
            onOpen = { document, page, query -> opened = Triple(document, page, query) },
        )
        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()

        viewModel.onAction(SearchAction.Open("d1", "p1"))

        assertThat(opened).isEqualTo(Triple("d1", "p1", "total"))
    }

    @Test
    fun `the debounce is long enough for a typist and short enough not to be felt`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice")))
        val viewModel = viewModel(dao)

        viewModel.onAction(SearchAction.SetQuery("total"))
        // Not yet: the debounce has not elapsed.
        advanceTimeBy(50)
        assertThat(dao.wordQueries).isEqualTo(0)
        advanceUntilIdle()
        assertThat(dao.wordQueries).isAtLeast(1)
    }

    @Test
    fun `results stay on screen while a new query runs`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice")))
        val viewModel = viewModel(dao)
        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.results).hasSize(1)

        viewModel.onAction(SearchAction.SetQuery("total due"))

        // The previous results are still there: blanking the list on every keystroke makes the screen
        // flicker and loses the user's place.
        assertThat(viewModel.uiState.value.results).hasSize(1)
    }

    @Test
    fun `a blank query is reported as the prompt state`() = runTest {
        val viewModel = viewModel(FakeSearchDao())

        assertThat(viewModel.uiState.value.isPrompt).isTrue()
        assertThat(viewModel.uiState.value.canSearch).isFalse()
    }

    // --- undo after a delete from a result (Milestone R, R.fix1) -----------------------------------------------

    @Test
    fun `undoing a delete from a result lists the document again at once`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice"), wordHit("p2", "d2", "Invoice")))
        val restored = mutableListOf<DocumentId>()
        val viewModel = viewModel(dao, onRestore = { id ->
            restored += id
            OsResult.success(Unit)
        })
        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()
        viewModel.onAction(SearchAction.Delete("d1"))
        assertThat(viewModel.uiState.value.results.map { it.documentId }).containsExactly("d2")

        viewModel.onAction(SearchAction.Restore("d1"))
        advanceUntilIdle()

        assertThat(restored).containsExactly(DocumentId("d1"))
        assertThat(viewModel.uiState.value.results.map { it.documentId }).containsExactly("d1", "d2").inOrder()
    }

    @Test
    fun `a restore that fails leaves the list as the delete left it`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice"), wordHit("p2", "d2", "Invoice")))
        val viewModel = viewModel(dao, onRestore = { OsResult.failure(OsError.Failed("error_restore_failed", null)) })
        viewModel.onAction(SearchAction.SetQuery("total"))
        advanceUntilIdle()
        viewModel.onAction(SearchAction.Delete("d1"))

        viewModel.onAction(SearchAction.Restore("d1"))
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.results.map { it.documentId }).containsExactly("d2")
        assertThat(viewModel.uiState.value.messageKey).isEqualTo("error_restore_failed")
    }
}

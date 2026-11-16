// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import app.openscanner.core.common.OsResult
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.database.ScanHitRow
import app.openscanner.core.database.SearchDao
import app.openscanner.core.database.SearchHitRow
import app.openscanner.core.database.UnindexedRow
import app.openscanner.core.domain.search.NaturalSearch
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.domain.search.SemanticIndex
import app.openscanner.core.domain.search.SmartFolder
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeSemanticDao
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.TestWindow
import app.openscanner.core.testing.ThemeVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The search screen in every variant of the matrix (M1 plan 1.1-11).
 *
 * The view model takes a `SearchProvider`, and `SearchProvider` takes a `SearchDao` — so a fake DAO is
 * enough and **no SQLite is involved**. That matters beyond speed: a screenshot that depends on a real
 * index would change whenever the index's ordering changed, and the baseline is supposed to pin the
 * *screen's* layout, not the database's behaviour. The real DAO has its own tests.
 *
 * Three states get a baseline, because they are three different layouts rather than one layout with
 * different text: nothing typed, nothing found, and a list of results.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SearchScreenshotTest(
    private val variant: ThemeVariant,
    /** The window class (FR-UX-008), or null for the device default that the first baselines were taken at. */
    private val window: TestWindow?,
) {
    private val screenshot = OsScreenshotRule(variant, window)

    /** A baseline name, with the window class after it when the screen was taken at one. */
    private fun named(base: String): String = window?.let { "${base}_${it.name.lowercase()}" } ?: base

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun searchPrompt() {
        // Nothing typed: the field is focused and the screen says what to do rather than showing an empty
        // list, which is the state a user sees on every visit.
        screenshot.setContent { SearchScreen(viewModel = viewModel(indexed = 12)) }
        screenshot.capture(named("search_prompt"))
    }

    @Test
    fun searchPromptWithSmartViews() {
        // Nothing typed, with two saved folders: the views under the field are the timeline and each folder with its count.
        // The folders are read when the screen's view model is built, so the main dispatcher has to be in place first.
        setMainDispatcher()
        screenshot.setContent {
            SearchScreen(
                viewModel = viewModel(
                    indexed = 12,
                    words = listOf(wordHit(pageId = "p1", title = "Invoice March", snippet = "…total [invoice] due…")),
                    folders = listOf(
                        SmartFolder(id = "f1", name = "Invoice", query = "invoice", createdAt = 1L),
                        SmartFolder(id = "f2", name = "Receipts over 50", query = "receipts over 50", createdAt = 2L),
                    ),
                ),
            )
        }
        screenshot.capture(named("search_prompt_smart_views"))
    }

    @Test
    fun searchAnswerWithFilters() {
        // A question with a filter: the line that says how it was read, the answer card with its page, then the results.
        setMainDispatcher()
        screenshot.setContent {
            SearchScreen(
                viewModel = viewModel(
                    indexed = 12,
                    words = listOf(
                        wordHit(pageId = "p1", title = "Invoice March", snippet = "…total [invoice] due…"),
                        wordHit(pageId = "p2", title = "Invoice April", snippet = "…[invoice] 4471…"),
                    ),
                ),
            )
        }
        val model = lastViewModel!!
        model.onAction(SearchAction.SetQuery("invoice receipts"))
        advancePastDebounce()
        assertTrue(
            model.uiState.value.parsed?.hasFilters == true,
            "the query must have been read as filters, or this baseline is the plain results state under another name",
        )
        screenshot.capture(named("search_answer_filters"))
    }

    @Test
    fun searchNoResults() {
        // A query that ran and matched nothing. `hasSearched` is what makes this different from the prompt
        // above, and the two messages are different sentences — which is exactly why it needs the same
        // dispatcher treatment as `searchWithResults`: without it `hasSearched` stays false and this baseline
        // is a **second copy of the prompt** under a name that claims otherwise.
        setMainDispatcher()
        screenshot.setContent { SearchScreen(viewModel = viewModel(indexed = 12)) }
        val model = lastViewModel!!
        model.onAction(SearchAction.SetQuery("nothing matches this"))
        advancePastDebounce()
        assertTrue(
            model.uiState.value.hasSearched,
            "the query must have run, or this baseline is the prompt state wearing a different filename",
        )
        screenshot.capture(named("search_no_results"))
    }

    @Test
    fun searchWithResults() {
        // **Before `setContent`, and that ordering is the whole fix.** The view model is constructed *inside*
        // the composition, and its `init` block launches the collector that runs the search — so a main
        // dispatcher installed after `setContent` arrives too late, and the collector ends up launching on a
        // `Dispatchers.Main` that nothing drives.
        //
        // The query is "total", not "invoice": since M6 6.4 the parser reads "invoice" as a document type (a receipt-type
        // filter), which leaves no words for the word pass, so the question would be answered from the documents' first
        // pages instead and never reach these hits. "total" is not a filter word, so the fixture's word hits are what answer it.
        setMainDispatcher()
        screenshot.setContent {
            SearchScreen(
                viewModel = viewModel(
                    indexed = 12,
                    words = listOf(
                        wordHit(pageId = "p1", title = "Invoice March", snippet = "…amount [total] due…"),
                        wordHit(pageId = "p2", title = "Invoice April", snippet = "…[total] 4471…"),
                        wordHit(pageId = "p3", title = "Receipt", snippet = "…thanks for the [total]…", titleHit = true),
                    ),
                ),
            )
        }
        val model = lastViewModel!!
        // **The `search_results` baseline was pinning the prompt state, and nothing caught it.**
        //
        // Two defects, stacked, and the assertions below are what surfaced them:
        //
        // 1. `viewModelScope` runs on `Dispatchers.Main`, and **nothing in the screenshot lane provides one**.
        //    So `onAction(SetQuery)` updated `state` synchronously — which is why the field showed "invoice" —
        //    but the `init` block's collector, which is what actually runs the search, never ran. The screen
        //    took the `results.isEmpty()` branch and rendered "Search your scans" under the name
        //    `search_results`.
        // 2. The search is behind a `debounce(250)`, so even with a Main dispatcher installed the work needs
        //    **virtual time advanced** before the results arrive.
        //
        // Both are fixed here rather than in the lane, because this is the only screenshot that drives an
        // action after composition — so installing a main dispatcher into `OsScreenshotRule` would change the
        // behaviour of twenty other baselines to fix one test.
        setMainDispatcher()
        model.onAction(SearchAction.SetQuery("total"))
        advancePastDebounce()
        assertEquals(
            "total",
            model.uiState.value.query,
            "the query must reach the view model before the capture, or this test photographs the prompt",
        )
        // This is the assertion that makes the defect above impossible to reintroduce: a screenshot test whose
        // subject did not render is worse than no test, because it looks like coverage.
        assertTrue(
            model.uiState.value.results.isNotEmpty(),
            "the results must have arrived before the capture. Found results=${model.uiState.value.results.size} " +
                "hasSearched=${model.uiState.value.hasSearched} searching=${model.uiState.value.searching} — " +
                "without this the baseline silently pins the prompt state again.",
        )
        screenshot.capture(named("search_results"))
    }

    @Test
    fun searchActionsLeadResults() {
        // A short word that names many tools and settings, and documents too (N2, device pass D5-002). The actions are the result
        // list's first rows and scroll with it: they sat in a fixed column above it, and the list kept a strip under the dock that
        // could be neither read nor scrolled. The baseline shows the actions at the top of the list and the list's first rows below.
        setMainDispatcher()
        val actions = (1..6).map { n ->
            FindCandidate<() -> Unit>(title = "Total tool $n", subtitle = "What tool $n does", words = emptyList(), value = {})
        }
        screenshot.setContent {
            SearchScreen(
                viewModel = viewModel(
                    indexed = 12,
                    words = listOf(
                        wordHit(pageId = "p1", title = "Invoice March", snippet = "…amount [total] due…"),
                        wordHit(pageId = "p2", title = "Invoice April", snippet = "…[total] 4471…"),
                    ),
                ),
                topLevel = true,
                actionCandidates = actions,
            )
        }
        val model = lastViewModel!!
        model.onAction(SearchAction.SetQuery("total"))
        advancePastDebounce()
        assertTrue(model.uiState.value.results.isNotEmpty(), "the results must have arrived, or the actions sit over the prompt")
        screenshot.capture(named("search_actions_results"))
    }

    /**
     * A view model over a fake DAO.
     *
     * `ViewDispatchers` from `core:testing` replaces the four dispatchers with one test dispatcher, so the
     * debounce inside the view model does not depend on wall-clock time.
     */
    private fun viewModel(
        indexed: Int,
        words: List<SearchHitRow> = emptyList(),
        folders: List<SmartFolder> = emptyList(),
    ): SearchViewModel {
        val provider = SearchProvider(
            dao = FakeSearchDao(words = words, indexed = indexed),
            dispatchers = TestDispatchers(eager = true),
        )
        // The live library: every document a word hit names is in it, so the hits are shown as the index found them.
        val store = FakeDocumentStore()
        runBlocking {
            words.map { it.documentId }.distinct().forEach { id ->
                store.documents.insert(
                    DocumentEntity(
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
                    ),
                )
            }
        }
        // Each hit's snippet, with its brackets removed, is the page's text: enough for the answer card to have a sentence.
        val semanticDao = FakeSemanticDao()
        words.forEach { hit ->
            semanticDao.addPage(
                pageId = hit.pageId,
                documentId = hit.documentId,
                text = hit.snippet.replace("[", "").replace("]", ""),
            )
        }
        val natural = NaturalSearch(
            words = provider,
            semantic = SemanticIndex(semanticDao, TestDispatchers(eager = true), dimension = 3),
            semanticDao = semanticDao,
            documents = store.documents,
            pages = store.pages,
            dispatchers = TestDispatchers(eager = true),
        )
        return SearchViewModel(
            searchProvider = provider,
            search = natural,
            smartFolders = flowOf(folders),
            libraryChanges = emptyFlow(),
            onSaveFolder = { name, query -> OsResult.success(SmartFolder("f1", name, query, 0L)) },
            onRemoveFolder = { OsResult.success(Unit) },
            onDelete = { OsResult.success(Unit) },
            onRestore = { OsResult.success(Unit) },
            onOpen = { _, _, _ -> },
        ).also { lastViewModel = it }
    }

    /** Set by [viewModel] so a test can drive the screen after `setContent`, which takes no return value. */
    private var lastViewModel: SearchViewModel? = null

    /** The main dispatcher installed for a test that drives an action; null when none is installed. */
    private var mainDispatcher: TestDispatcher? = null

    /**
     * Installs the main dispatcher `viewModelScope` needs.
     *
     * `Dispatchers.setMain` is global state, so it is paired with [advancePastDebounce], which resets it. It is
     * confined to this class rather than added to `OsScreenshotRule` because **this is the only screenshot test
     * that drives an action after composition** — installing a main dispatcher into the shared rule would
     * change how twenty other baselines settle in order to fix one.
     */
    private fun setMainDispatcher() {
        val dispatcher = UnconfinedTestDispatcher()
        mainDispatcher = dispatcher
        Dispatchers.setMain(dispatcher)
    }

    /**
     * Advances virtual time past the view model's debounce, then removes the main dispatcher again.
     *
     * The advance is the whole point: the search sits behind `debounce(DEBOUNCE_MS)`, so installing a main
     * dispatcher alone gets the collector running but yields no results until time moves.
     */
    private fun advancePastDebounce() {
        mainDispatcher?.scheduler?.advanceTimeBy(SearchViewModel.DEBOUNCE_MS + 50)
        mainDispatcher?.scheduler?.runCurrent()
        Dispatchers.resetMain()
        mainDispatcher = null
    }

    /** A DAO that answers from memory; the screen's layout is what is under test. */
    private class FakeSearchDao(
        private val words: List<SearchHitRow>,
        private val indexed: Int,
    ) : SearchDao {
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
        ): List<SearchHitRow> = words

        override suspend fun searchSubstring(
            match: String,
            needle: String,
            limit: Int,
            filtered: Boolean,
            docIds: List<String>,
        ): List<ScanHitRow> = emptyList()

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
        ): List<ScanHitRow> = emptyList()

        override suspend fun indexedPageCount(): Int = indexed

        override suspend fun indexedDocumentCount(): Int = 1

        override suspend fun clear() = Unit

        override suspend fun indexedTextOf(pageId: String): String? = null

        override suspend fun hasPage(pageId: String): Int = 0

        override suspend fun unindexed(after: String, limit: Int): List<UnindexedRow> = emptyList()

        override suspend fun rebuildWords() = Unit

        override suspend fun rebuildSubstrings() = Unit
    }

    /** One word-pass hit; a title hit is a row the screen badges. */
    private fun wordHit(
        pageId: String,
        title: String,
        snippet: String,
        titleHit: Boolean = false,
    ): SearchHitRow = SearchHitRow(
        pageId = pageId,
        documentId = "d_$pageId",
        title = title,
        // The index marks a match with control characters (SearchDao); the readable fixture brackets become those marks.
        snippet = snippet.replace('[', '\u0001').replace(']', '\u0002'),
        score = -1.0,
        titleMatched = titleHit,
        updatedAt = 0L,
    )

    companion object {
        /**
         * The no-window baselines over the full matrix, then the same matrix at each window class (FR-UX-008), so the
         * results list is seen at a phone, a medium window and a wide one in every theme, glass tier, direction and
         * font scale.
         */
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun cases(): List<Array<Any?>> =
            ThemeVariant.all.map { arrayOf<Any?>(it, null) } +
                ThemeVariant.all.flatMap { variant ->
                    TestWindow.windowClasses.map { window -> arrayOf<Any?>(variant, window) }
                }
    }
}

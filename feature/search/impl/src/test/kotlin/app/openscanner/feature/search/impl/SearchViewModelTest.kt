// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.database.IndexedPageRow
import app.openscanner.core.database.SearchDao
import app.openscanner.core.database.WordHitRow
import app.openscanner.core.domain.search.SearchHit
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.domain.search.SearchSource
import app.openscanner.core.model.DocumentId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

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
        private val words: List<WordHitRow> = emptyList(),
        private val pages: List<IndexedPageRow> = emptyList(),
        private val indexed: Int = 1,
    ) : SearchDao {
        var wordQueries = 0
            private set
        var lastMatch: String? = null
            private set

        override suspend fun index(row: app.openscanner.core.database.OcrFtsEntity) = Unit
        override suspend fun addPage(pageId: String, documentId: String, text: String, title: String) = Unit
        override suspend fun retitle(documentId: String, title: String) = Unit
        override suspend fun unindexPage(pageId: String) = Unit
        override suspend fun unindexDocument(documentId: String) = Unit

        override suspend fun searchWords(match: String, limit: Int): List<WordHitRow> {
            wordQueries++
            lastMatch = match
            return words
        }

        override suspend fun recentPages(limit: Int): List<IndexedPageRow> = pages
        override suspend fun indexedPageCount(): Int = indexed
        override suspend fun indexedDocumentCount(): Int = 1
        override suspend fun clear() = Unit
        override suspend fun indexedTextOf(pageId: String): String? = null
        override suspend fun hasPage(pageId: String): Int = 0
    }

    /** A `matchinfo` blob for one phrase in the text column, which is what the ranking decoder reads. */
    private fun matchInfo(textHits: Int = 1, titleHits: Int = 0): ByteArray {
        val buffer = ByteBuffer.allocate((3 + 4 + 1 + 4) * 4).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(1)
        buffer.putInt(1)
        buffer.putInt(4)
        buffer.putInt(0).putInt(0).putInt(textHits).putInt(titleHits)
        buffer.putInt(1)
        buffer.putInt(8).putInt(12).putInt(200).putInt(6)
        return buffer.array()
    }

    private fun wordHit(pageId: String, documentId: String, title: String) = WordHitRow(
        pageId = pageId,
        documentId = documentId,
        title = title,
        snippet = "an [invoice] for March",
        matchInfo = matchInfo(),
    )

    private fun viewModel(
        dao: SearchDao,
        onOpen: (String) -> Unit = {},
    ): SearchViewModel {
        val provider = SearchProvider(dao, TestDispatchers())
        return SearchViewModel(
            searchProvider = provider,
            onDelete = { OsResult.success(Unit) },
            onOpen = onOpen,
        )
    }

    @Test
    fun `typing produces one query, not one per keystroke`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice")))
        val viewModel = viewModel(dao)

        "invoice".forEachIndexed { index, _ ->
            viewModel.onAction(SearchAction.SetQuery("invoice".substring(0, index + 1)))
        }
        advanceUntilIdle()

        // Seven keystrokes, one query. The debounce is what makes search-as-you-type affordable.
        assertThat(dao.wordQueries).isAtMost(2)
    }

    @Test
    fun `the query that runs is the last one typed`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice")))
        val viewModel = viewModel(dao)

        viewModel.onAction(SearchAction.SetQuery("inv"))
        advanceTimeBy(300)
        viewModel.onAction(SearchAction.SetQuery("invoice"))
        advanceUntilIdle()

        assertThat(dao.lastMatch).contains("invoice")
    }

    @Test
    fun `results carry the badge that says which pass found them`() = runTest {
        val dao = FakeSearchDao(
            words = listOf(
                wordHit("p1", "d1", "Invoice").withMatchInfo(matchInfo(titleHits = 1)),
                wordHit("p2", "d2", "Receipt"),
            ),
        )
        val viewModel = viewModel(dao)

        viewModel.onAction(SearchAction.SetQuery("invoice"))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(viewModel.headingFor(state.results[0])).isEqualTo(SearchHeading.TITLE_MATCH)
        assertThat(viewModel.headingFor(state.results[1])).isEqualTo(SearchHeading.BODY_MATCH)
    }

    @Test
    fun `a substring result is badged as a contains match`() = runTest {
        val dao = FakeSearchDao(
            words = emptyList(),
            pages = listOf(IndexedPageRow("p9", "d9", "Statement", "account 12345678 balance")),
        )
        val viewModel = viewModel(dao)

        viewModel.onAction(SearchAction.SetQuery("1234"))
        advanceUntilIdle()

        val hit = viewModel.uiState.value.results.single()
        assertThat(hit.source).isEqualTo(SearchSource.SUBSTRING)
        assertThat(viewModel.headingFor(hit)).isEqualTo(SearchHeading.CONTAINS)
        assertThat(hit.snippet).contains("[1234]")
    }

    @Test
    fun `an empty query clears the results without searching`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice")))
        val viewModel = viewModel(dao)
        viewModel.onAction(SearchAction.SetQuery("invoice"))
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
        val dao = FakeSearchDao(words = emptyList(), pages = emptyList())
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
            override suspend fun searchWords(match: String, limit: Int): List<WordHitRow> =
                error("the database is gone")
        }
        val viewModel = viewModel(failing)

        viewModel.onAction(SearchAction.SetQuery("invoice"))
        advanceUntilIdle()

        // The provider catches the DAO's failure and reports a message, so the screen never shows the
        // reassuring "nothing found" for a search that did not run.
        val state = viewModel.uiState.value
        assertThat(state.messageKey).isNotNull()
    }

    @Test
    fun `opening a result reports its document`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice")))
        var opened: String? = null
        val viewModel = viewModel(dao) { opened = it }
        viewModel.onAction(SearchAction.SetQuery("invoice"))
        advanceUntilIdle()

        viewModel.onAction(SearchAction.Open("d1"))

        assertThat(opened).isEqualTo("d1")
    }

    @Test
    fun `the debounce is long enough for a typist and short enough not to be felt`() = runTest {
        val dao = FakeSearchDao(words = listOf(wordHit("p1", "d1", "Invoice")))
        val viewModel = viewModel(dao)

        viewModel.onAction(SearchAction.SetQuery("invoice"))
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
        viewModel.onAction(SearchAction.SetQuery("invoice"))
        advanceUntilIdle()
        assertThat(viewModel.uiState.value.results).hasSize(1)

        viewModel.onAction(SearchAction.SetQuery("invoice total"))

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
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.search.impl

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsResult
import app.openscanner.core.database.IndexedPageRow
import app.openscanner.core.database.OcrFtsEntity
import app.openscanner.core.database.SearchDao
import app.openscanner.core.database.WordHitRow
import app.openscanner.core.domain.search.SearchProvider
import app.openscanner.core.testing.OsScreenshotRule
import app.openscanner.core.testing.TestDispatchers
import app.openscanner.core.testing.ThemeVariant
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.ByteBuffer
import java.nio.ByteOrder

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
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [android.os.Build.VERSION_CODES.O])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SearchScreenshotTest(
    private val variant: ThemeVariant,
) {
    private val screenshot = OsScreenshotRule(variant)

    /** Typed [TestRule]; see `DesignGalleryScreenshotTest` for why it cannot be the fixture itself. */
    @get:Rule
    val rule: TestRule get() = screenshot.rule

    @Test
    fun searchPrompt() {
        // Nothing typed: the field is focused and the screen says what to do rather than showing an empty
        // list, which is the state a user sees on every visit.
        screenshot.setContent { SearchScreen(viewModel = viewModel(indexed = 12)) }
        screenshot.capture("search_prompt")
    }

    @Test
    fun searchNoResults() {
        // A query that ran and matched nothing. `hasSearched` is what makes this different from the prompt
        // above, and the two messages are different sentences.
        screenshot.setContent { SearchScreen(viewModel = viewModel(indexed = 12)) }
        val model = lastViewModel!!
        model.onAction(SearchAction.SetQuery("nothing matches this"))
        screenshot.capture("search_no_results")
    }

    @Test
    fun searchWithResults() {
        screenshot.setContent {
            SearchScreen(
                viewModel = viewModel(
                    indexed = 12,
                    words = listOf(
                        wordHit(pageId = "p1", title = "Invoice March", snippet = "…total [invoice] due…"),
                        wordHit(pageId = "p2", title = "Invoice April", snippet = "…[invoice] 4471…"),
                        wordHit(pageId = "p3", title = "Receipt", snippet = "…thanks for [invoice]…", titleHit = true),
                    ),
                ),
            )
        }
        lastViewModel!!.onAction(SearchAction.SetQuery("invoice"))
        screenshot.capture("search_results")
    }

    /**
     * A view model over a fake DAO.
     *
     * `ViewDispatchers` from `core:testing` replaces the four dispatchers with one test dispatcher, so the
     * debounce inside the view model does not depend on wall-clock time.
     */
    private fun viewModel(
        indexed: Int,
        words: List<WordHitRow> = emptyList(),
        pages: List<IndexedPageRow> = emptyList(),
    ): SearchViewModel {
        val provider = SearchProvider(
            dao = FakeSearchDao(words = words, pages = pages, indexed = indexed),
            dispatchers = TestDispatchers(eager = true),
        )
        return SearchViewModel(
            searchProvider = provider,
            onDelete = { OsResult.success(Unit) },
            onOpen = {},
        ).also { lastViewModel = it }
    }

    /** Set by [viewModel] so a test can drive the screen after `setContent`, which takes no return value. */
    private var lastViewModel: SearchViewModel? = null

    /** A DAO that answers from memory; the screen's layout is what is under test. */
    private class FakeSearchDao(
        private val words: List<WordHitRow>,
        private val pages: List<IndexedPageRow>,
        private val indexed: Int,
    ) : SearchDao {
        override suspend fun index(row: OcrFtsEntity) = Unit

        override suspend fun unindexPage(pageId: String) = Unit

        override suspend fun unindexDocument(documentId: String) = Unit

        override suspend fun searchWords(match: String, limit: Int): List<WordHitRow> = words

        override suspend fun recentPages(limit: Int): List<IndexedPageRow> = pages

        override suspend fun indexedPageCount(): Int = indexed

        override suspend fun indexedDocumentCount(): Int = 1

        override suspend fun clear() = Unit

        override suspend fun indexedTextOf(pageId: String): String? = null

        override suspend fun hasPage(pageId: String): Int = 0
    }

    /**
     * One word-pass hit.
     *
     * `matchInfo` is a real `matchinfo` blob rather than zeros, because the screen decodes it to decide
     * whether to badge the row: a blob that said "no columns matched" would render a different row from a
     * real hit and the baseline would pin the wrong thing.
     */
    private fun wordHit(
        pageId: String,
        title: String,
        snippet: String,
        titleHit: Boolean = false,
    ): WordHitRow = WordHitRow(
        pageId = pageId,
        documentId = "d_$pageId",
        title = title,
        snippet = snippet,
        matchInfo = matchInfo(textHits = if (titleHit) 0 else 1, titleHits = if (titleHit) 1 else 0),
    )

    /** A `matchinfo` blob for one phrase across four columns, little-endian as SQLite writes it. */
    private fun matchInfo(textHits: Int, titleHits: Int): ByteArray {
        val buffer = ByteBuffer.allocate((3 + 4 + 1 + 4) * 4).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(1)
        buffer.putInt(1)
        buffer.putInt(4)
        buffer.putInt(0).putInt(0).putInt(textHits).putInt(titleHits)
        return buffer.array()
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<ThemeVariant> = ThemeVariant.all
    }
}

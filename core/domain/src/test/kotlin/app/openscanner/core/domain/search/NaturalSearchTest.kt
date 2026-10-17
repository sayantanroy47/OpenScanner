// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.database.PageEntity
import app.openscanner.core.model.DocumentId
import app.openscanner.core.testing.FakeDocumentStore
import app.openscanner.core.testing.FakeSemanticDao
import app.openscanner.core.testing.MatchingSearchDao
import app.openscanner.core.testing.TestDispatchers
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * The whole question path on an in-memory library: parsing, word and vector candidates, the live check, the filters and
 * the cited answer. The library holds six documents, each with a reason to be left out of some answers.
 */
class NaturalSearchTest {
    private val store = FakeDocumentStore()
    private val words = MatchingSearchDao()
    private val semanticDao = FakeSemanticDao()
    private val semantic = SemanticIndex(semanticDao, TestDispatchers(eager = true), dimension = 3)
    private val search = NaturalSearch(
        words = SearchProvider(words, TestDispatchers(eager = true)),
        semantic = semantic,
        semanticDao = semanticDao,
        documents = store.documents,
        pages = store.pages,
        dispatchers = TestDispatchers(eager = true),
        zone = ZoneOffset.UTC,
        today = { TODAY },
    )

    private fun millis(date: LocalDate): Long = date.atTime(10, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    /** Adds a document with one page of text, and indexes that page the way the app does. Page ids follow document ids. */
    private suspend fun add(
        id: String,
        title: String,
        docType: String,
        created: LocalDate,
        text: String,
        pinned: Boolean = false,
        trashed: Boolean = false,
        draft: Boolean = false,
    ) {
        store.documents.insert(
            DocumentEntity(
                id = id,
                kind = "SCAN",
                title = title,
                docType = docType,
                typeConfidence = null,
                pageCount = 1,
                sizeBytes = 1L,
                pinned = pinned,
                color = null,
                sourceMode = "document",
                processingState = "IDLE",
                createdAt = millis(created),
                updatedAt = millis(created),
                trashedAt = if (trashed) millis(created) else null,
                isDraft = draft,
            ),
        )
        val pageId = "p" + id.drop(1)
        store.pages.upsert(
            PageEntity(
                id = pageId,
                documentId = id,
                pageIndex = 0,
                originalPath = "/o.jpg",
                recipeJson = "{}",
                recipeVersion = 1,
                engineVersion = "test",
                renderPath = null,
                thumbPath = null,
                width = 10,
                height = 10,
                originalHash = "h",
            ),
        )
        words.addPage(pageId, id, text, title, 0L)
        semanticDao.addPage(pageId, id, text)
    }

    private suspend fun libraryOfSix() {
        add("d1", "IKEA chair", "receipt", LocalDate.of(2025, 6, 2), "IKEA receipt. Total 642.00 EUR.")
        add("d2", "IKEA lamp", "receipt", LocalDate.of(2025, 6, 2), "IKEA lamp receipt. Total 42.00 EUR.")
        add("d3", "IKEA desk", "passport", LocalDate.of(2025, 6, 2), "IKEA desk passport. Valid 2030.")
        add("d4", "IKEA shelf", "receipt", LocalDate.of(2024, 3, 1), "IKEA shelf receipt. Total 900.00 EUR.")
        add("d5", "IKEA old", "receipt", LocalDate.of(2025, 6, 2), "IKEA old receipt. Total 700.00 EUR.", trashed = true)
        add("d6", "IKEA draft", "receipt", LocalDate.of(2025, 6, 2), "IKEA draft. Total 800.00.", draft = true)
    }

    @Test
    fun `a question with filters and words keeps only the documents that meet every filter`() = runTest {
        libraryOfSix()

        val results = search.ask("invoices over 500 from IKEA in 2025").getOrNull()!!

        assertThat(results.parsed.text).isEqualTo("IKEA")
        assertThat(results.hits.map { it.pageId }).containsExactly("p1")
        assertThat(results.hits.single().source).isEqualTo(SearchSource.WORD)
    }

    @Test
    fun `the answer is the sentence that holds the question's words, cited to its page`() = runTest {
        libraryOfSix()

        val results = search.ask("invoices over 500 from IKEA in 2025").getOrNull()!!

        assertThat(results.answer!!.direct!!.sentence).isEqualTo("IKEA receipt.")
        assertThat(results.answer!!.citations.single().pageNumber).isEqualTo(1)
    }

    @Test
    fun `a question that is only filters lists every live document that meets them, with no answer`() = runTest {
        libraryOfSix()

        val results = search.ask("receipts in 2025").getOrNull()!!

        assertThat(results.hits.map { it.pageId }).containsExactly("p1", "p2")
        assertThat(results.hits.all { it.source == SearchSource.FILTER }).isTrue()
        assertThat(results.answer).isNull()
    }

    @Test
    fun `a passport filter finds the passport alone`() = runTest {
        libraryOfSix()

        assertThat(search.ask("passport").getOrNull()!!.hits.map { it.pageId }).containsExactly("p3")
    }

    @Test
    fun `an amount filter reads the amounts in each document's text`() = runTest {
        libraryOfSix()

        val results = search.ask("total over 600").getOrNull()!!

        assertThat(results.hits.map { it.pageId }).containsExactly("p1", "p4").inOrder()
    }

    @Test
    fun `trashed and draft documents never appear, even when their words match`() = runTest {
        libraryOfSix()

        val pageIds = search.ask("IKEA").getOrNull()!!.hits.map { it.pageId }

        assertThat(pageIds).containsExactly("p1", "p2", "p3", "p4").inOrder()
    }

    @Test
    fun `a question limited to some documents finds only the pages in them, word and filter alike`() = runTest {
        libraryOfSix()
        val scope = listOf(DocumentId("d2"), DocumentId("d3"))

        val byWords = search.ask("IKEA", within = scope).getOrNull()!!
        assertThat(byWords.hits.map { it.pageId }).containsExactly("p2", "p3")

        val byFilterOnly = search.ask("receipts in 2025", within = scope).getOrNull()!!
        assertThat(byFilterOnly.hits.map { it.pageId }).containsExactly("p2")
    }

    @Test
    fun `an empty scope finds nothing, rather than the whole library`() = runTest {
        libraryOfSix()

        val results = search.ask("IKEA", within = emptyList()).getOrNull()!!

        assertThat(results.hits).isEmpty()
        assertThat(results.answer).isNull()
    }

    @Test
    fun `a question with no filters is searched as typed, and both words must be found`() = runTest {
        libraryOfSix()

        val results = search.ask("ikea shelf").getOrNull()!!

        assertThat(results.parsed.hasFilters).isFalse()
        assertThat(results.hits.map { it.pageId }).containsExactly("p4")
    }

    @Test
    fun `the first three matching pages are cited, in rank order`() = runTest {
        libraryOfSix()

        val results = search.ask("IKEA").getOrNull()!!

        assertThat(results.answer!!.citations.map { it.pageNumber }).containsExactly(1, 1, 1)
        assertThat(results.answer!!.citations.map { it.documentId }).containsExactly("d1", "d2", "d3").inOrder()
    }

    @Test
    fun `a pinned filter finds the pinned document alone`() = runTest {
        libraryOfSix()
        add("d7", "IKEA pinned", "receipt", LocalDate.of(2025, 1, 5), "IKEA pinned. Total 5.", pinned = true)

        assertThat(search.ask("pinned").getOrNull()!!.hits.map { it.pageId }).containsExactly("p7")
    }

    @Test
    fun `an empty question gives no results and no error`() = runTest {
        libraryOfSix()

        val results = search.ask("   ").getOrNull()!!

        assertThat(results.hits).isEmpty()
        assertThat(results.answer).isNull()
    }

    @Test
    fun `a page found only by its meaning is a vector hit, with the chunk's text as its snippet`() = runTest {
        add("d2", "IKEA lamp", "receipt", LocalDate.of(2025, 6, 2), "IKEA lamp receipt. Total 42.00 EUR.")
        semantic.indexPage("p2", "d2", "IKEA lamp receipt. Total 42.00 EUR.")
        val chunk = semanticDao.chunksOfPage("p2").single().id
        semantic.storeEmbedding(chunk, floatArrayOf(1f, 0f, 0f))

        val results = search.ask("sofa", queryVector = floatArrayOf(1f, 0f, 0f)).getOrNull()!!

        assertThat(results.hits.map { it.pageId }).containsExactly("p2")
        assertThat(results.hits.single().source).isEqualTo(SearchSource.VECTOR)
        assertThat(results.hits.single().snippet).isEqualTo("IKEA lamp receipt. Total 42.00 EUR.")
    }

    @Test
    fun `a word hit and a vector hit for the same page are one result`() = runTest {
        add("d2", "IKEA lamp", "receipt", LocalDate.of(2025, 6, 2), "IKEA lamp receipt. Total 42.00 EUR.")
        semantic.indexPage("p2", "d2", "IKEA lamp receipt. Total 42.00 EUR.")
        semantic.storeEmbedding(semanticDao.chunksOfPage("p2").single().id, floatArrayOf(1f, 0f, 0f))

        val results = search.ask("lamp", queryVector = floatArrayOf(1f, 0f, 0f)).getOrNull()!!

        assertThat(results.hits.map { it.pageId }).containsExactly("p2")
        assertThat(results.hits.single().source).isEqualTo(SearchSource.WORD)
    }

    @Test
    fun `a vector hit for a document that is trashed is left out`() = runTest {
        add("d5", "IKEA old", "receipt", LocalDate.of(2025, 6, 2), "IKEA old receipt.", trashed = true)
        semantic.indexPage("p5", "d5", "IKEA old receipt.")
        semantic.storeEmbedding(semanticDao.chunksOfPage("p5").single().id, floatArrayOf(1f, 0f, 0f))

        val results = search.ask("sofa", queryVector = floatArrayOf(1f, 0f, 0f)).getOrNull()!!

        assertThat(results.hits).isEmpty()
    }

    @Test
    fun `a broken index is reported as a failure, not as no matches`() = runTest {
        libraryOfSix()
        words.failing = true

        val result = search.ask("IKEA")

        assertThat(result.isSuccess).isFalse()
        assertThat(result.errorOrNull()?.messageKey).isEqualTo("error_search_failed")
    }

    companion object {
        val TODAY: LocalDate = LocalDate.of(2026, 10, 17)
    }
}

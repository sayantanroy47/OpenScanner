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

    @Test
    fun `a question that is only filters lists a PDF document by its own search row`() = runTest {
        // A PDF document has no page rows; it used to be left out of every filter-only answer.
        store.documents.insert(
            DocumentEntity(
                id = "pdf1",
                kind = "PDF",
                title = "Contract",
                docType = "receipt",
                typeConfidence = null,
                pageCount = 3,
                sizeBytes = 1L,
                pinned = false,
                color = null,
                sourceMode = "import",
                processingState = "IDLE",
                createdAt = millis(LocalDate.of(2025, 6, 2)),
                updatedAt = millis(LocalDate.of(2025, 6, 2)),
                trashedAt = null,
                isDraft = false,
            ),
        )

        val results = search.ask("receipts in 2025").getOrNull()!!

        assertThat(results.hits.map { it.pageId }).containsExactly("pdf:pdf1")
    }

    @Test
    fun `a word question reads only the documents its hits name`() = runTest {
        // X7-019: the live check of a word question asks for its candidates' rows, not the whole library; the result is the same.
        libraryOfSix()
        repeat(50) { index ->
            add("d${10 + index}", "Unrelated $index", "receipt", LocalDate.of(2025, 1, 1), "Nothing to see here.")
        }

        val results = search.ask("IKEA").getOrNull()!!

        assertThat(results.hits.map { it.documentId }).containsExactly("d1", "d2", "d3", "d4")
    }

    @Test
    fun `a word left out with without, not or a minus sign drops the documents that hold it`() = runTest {
        libraryOfSix()

        val results = search.ask("IKEA without desk").getOrNull()!!
        assertThat(results.parsed.filters.map { it.source }).containsExactly("without desk")
        assertThat(results.hits.map { it.pageId }).containsExactly("p1", "p2", "p4").inOrder()

        assertThat(search.ask("IKEA not desk").getOrNull()!!.hits.map { it.pageId })
            .containsExactly("p1", "p2", "p4").inOrder()
        assertThat(search.ask("IKEA -desk").getOrNull()!!.hits.map { it.pageId })
            .containsExactly("p1", "p2", "p4").inOrder()
    }

    @Test
    fun `a question that only leaves a word out lists the live documents without it`() = runTest {
        libraryOfSix()

        val results = search.ask("without desk").getOrNull()!!

        assertThat(results.hits.map { it.pageId }).containsExactly("p1", "p2", "p4")
        assertThat(results.hits.all { it.source == SearchSource.FILTER }).isTrue()
        assertThat(results.answer).isNull()
    }

    @Test
    fun `a left-out word is looked for in the title as well as the text`() = runTest {
        libraryOfSix()

        // "IKEA shelf" is the title of d4 and the first words of its text.
        assertThat(search.ask("IKEA without shelf").getOrNull()!!.hits.map { it.pageId })
            .containsExactly("p1", "p2", "p3").inOrder()
    }

    @Test
    fun `one long document takes no more than three places before the other documents, and its other pages follow`() = runTest {
        add("d1", "Lease contract", "document", LocalDate.of(2025, 6, 2), "contract alpha")
        addExtraPage("d1", "Lease contract", "p1a", 1, "contract alpha")
        addExtraPage("d1", "Lease contract", "p1b", 2, "contract alpha")
        addExtraPage("d1", "Lease contract", "p1c", 3, "contract alpha")
        addExtraPage("d1", "Lease contract", "p1d", 4, "contract alpha")
        add("d2", "Other contract", "document", LocalDate.of(2025, 6, 2), "contract beta")

        // Four places: the second document is among them, not behind the first document's four pages.
        assertThat(search.ask("contract", limit = 4).getOrNull()!!.hits.map { it.pageId })
            .containsExactly("p1", "p1a", "p1b", "p2").inOrder()
        assertThat(search.ask("contract").getOrNull()!!.hits.map { it.pageId })
            .containsExactly("p1", "p1a", "p1b", "p2", "p1c", "p1d").inOrder()
    }

    @Test
    fun `spreadByDocument keeps the first three pages of each document in front, and the rest after them, in rank order`() {
        fun hit(page: String, document: String) = SearchHit(
            pageId = page,
            documentId = document,
            title = "t",
            snippet = "",
            rank = 0.0,
            matchedInTitle = false,
            source = SearchSource.WORD,
        )
        val ranked = listOf(hit("a1", "A"), hit("a2", "A"), hit("a3", "A"), hit("a4", "A"), hit("b1", "B"), hit("c1", "C"))

        assertThat(spreadByDocument(ranked, 10).map { it.pageId })
            .containsExactly("a1", "a2", "a3", "b1", "c1", "a4").inOrder()
        assertThat(spreadByDocument(ranked, 3).map { it.pageId }).containsExactly("a1", "a2", "a3").inOrder()
    }

    @Test
    fun `a type word that is also a plain word finds the document that holds both words`() = runTest {
        // "table" names the table type, but this club letter is typed as a document, so "table tennis" must still find it.
        add("d7", "Table tennis club", "document", LocalDate.of(2025, 6, 2), "Table tennis club membership.")

        val results = search.ask("table tennis").getOrNull()!!

        assertThat(results.parsed.filters).hasSize(1)
        assertThat(results.hits.map { it.pageId }).containsExactly("p7")
    }

    @Test
    fun `a name that starts with a type word is found by its words`() = runTest {
        // "Bill" names the receipt type; the letter is not a receipt, and it holds "Bill Smith" as plain words.
        add("d7", "Bill Smith letter", "document", LocalDate.of(2025, 6, 2), "Letter from Bill Smith about the lease.")

        assertThat(search.ask("Bill Smith").getOrNull()!!.hits.map { it.pageId }).containsExactly("p7")
    }

    @Test
    fun `the documents the type word filters to come first, then the documents that hold the word as plain text`() = runTest {
        libraryOfSix()
        add("d7", "IKEA copy", "document", LocalDate.of(2025, 6, 2), "IKEA receipt copy, kept for the warranty.")

        val hits = search.ask("IKEA receipt").getOrNull()!!.hits

        // d1, d2 and d4 are receipts that hold IKEA; d7 is a document that holds both words as plain text, so it follows them.
        assertThat(hits.map { it.pageId }).containsExactly("p1", "p2", "p4", "p7").inOrder()
    }

    @Test
    fun `a left-out word is found only where a word starts with it`() = runTest {
        add("d7", "Current account", "document", LocalDate.of(2025, 6, 2), "Current account statement.")
        add("d8", "Rental agreement", "document", LocalDate.of(2025, 6, 2), "Rental agreement for the flat.")
        add("d9", "Parent letter", "document", LocalDate.of(2025, 6, 2), "Parent letter for school.")

        // "rent" leaves out "Rental", where it starts a word, and keeps "Current" and "Parent", where it is only inside one.
        assertThat(search.ask("without rent").getOrNull()!!.hits.map { it.pageId }).containsExactly("p7", "p9")
    }

    @Test
    fun `a question with a filter reads past the first word matches to find the document the filter keeps`() = runTest {
        // The fake index answers in the order its pages were added, so the one 2019 receipt is the 251st word match.
        repeat(250) { index ->
            add("d${100 + index}", "IKEA $index", "receipt", LocalDate.of(2025, 6, 2), "IKEA receipt $index.")
        }
        add("d999", "IKEA old", "receipt", LocalDate.of(2019, 3, 4), "IKEA receipt from 2019.")

        val results = search.ask("IKEA in 2019").getOrNull()!!

        assertThat(results.hits.map { it.documentId }).containsExactly("d999")
    }

    /** Adds one more page of text to a document already added, indexed the way [add] indexes its page. */
    private suspend fun addExtraPage(documentId: String, title: String, pageId: String, pageIndex: Int, text: String) {
        words.addPage(pageId, documentId, text, title, 0L)
        semanticDao.addPage(pageId, documentId, text, pageIndex)
    }

    companion object {
        val TODAY: LocalDate = LocalDate.of(2026, 10, 17)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsException
import app.openscanner.core.common.OsResult
import app.openscanner.core.database.DocumentDao
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.database.PageDao
import app.openscanner.core.database.PagePositionRow
import app.openscanner.core.database.SemanticDao
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The results of one question: how it was read, what matched, and the answer drawn from the matches (M6 6.4).
 *
 * @param parsed how the question was read, so the screen can show the filters it found and let the person remove one.
 * @param hits the matching documents' pages, best first.
 * @param answer the direct answer and its citations, or null when there were no words to answer with.
 */
data class NaturalResults(
    val parsed: ParsedQuery,
    val hits: List<SearchHit>,
    val answer: AnswerComposer.Answer?,
) {
    companion object {
        val EMPTY = NaturalResults(ParsedQuery(raw = "", text = "", filters = emptyList()), emptyList(), null)
    }
}

/**
 * Answers a question about the library in plain words (M6 6.4, FR-AI-014, FR-LIB-010).
 *
 * One path for every query, in four steps:
 *
 * 1. **Read the question.** [QueryParser] takes out the filters ("invoices", "over 500", "in 2025") and leaves the words.
 *    A question with no filters is searched exactly as typed, as it always was.
 * 2. **Find candidates.** Word search gives pages ranked by the index. When the embedding index holds vectors and the
 *    caller supplies one for the question, the vector search gives pages ranked by meaning, and the two rankings are
 *    fused. A question that is only filters has no words, so its candidates are every live document.
 * 3. **Keep what meets the filters.** A candidate is dropped when its document is trashed, a draft, or fails a filter.
 *    The live documents are read once, so trash and drafts never need a query each.
 * 4. **Answer from the best pages.** [AnswerComposer] takes the best sentence from the top pages, with their page numbers.
 *
 * @param queryVector the question's embedding, or null when no embedding model has produced one. Null is the state every
 *   build is in until a model is delivered, and the search then runs on words and filters alone.
 */
class NaturalSearch(
    private val words: SearchProvider,
    private val semantic: SemanticIndex,
    private val semanticDao: SemanticDao,
    private val documents: DocumentDao,
    private val pages: PageDao,
    private val dispatchers: AppDispatchers,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val today: () -> LocalDate = { LocalDate.now(zone) },
) {
    /**
     * @param within the documents the question is limited to (a tag or folder filter), or null for the whole library. Applied to
     *   the word search and to every candidate, so a filter-only question and a vector hit honour it too.
     */
    suspend fun ask(
        query: String,
        queryVector: FloatArray? = null,
        limit: Int = SearchProvider.DEFAULT_LIMIT,
        within: List<DocumentId>? = null,
    ): OsResult<NaturalResults> = withContext(dispatchers.io) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext OsResult.success(NaturalResults.EMPTY)
        guarded { run(trimmed, queryVector, limit, within) }
    }

    private suspend fun run(query: String, queryVector: FloatArray?, limit: Int, within: List<DocumentId>?): NaturalResults {
        val parsed = QueryParser.parse(query, today())
        val text = if (parsed.hasFilters) parsed.text else query
        val live: Map<String, DocumentEntity> = liveDocuments(within)

        val wordHits: List<SearchHit> =
            if (text.isBlank()) emptyList() else words.search(text, CANDIDATES, within).getOrThrow()
        val vectorHits: List<VectorHit> =
            if (queryVector == null || text.isBlank()) emptyList() else semantic.topK(queryVector, VECTOR_CANDIDATES)

        val hits: List<SearchHit> = if (text.isBlank()) {
            filterOnly(parsed, live, limit)
        } else {
            wordAndVectorHits(parsed, live, wordHits, vectorHits, limit)
        }

        // A question made only of filter words is also a question of words: "invoice" asks for invoices, and when no document is
        // one (none was classified, or the one the person means is just called that) it is searched again as plain words, so the
        // document titled "invoice", or with the word on a page, is still found rather than "Nothing found". A question with words
        // of its own ("total passports") keeps its filters strictly: nothing found is then the answer.
        if (hits.isEmpty() && parsed.hasFilters && text.isBlank()) {
            val plain = ParsedQuery(raw = query, text = query, filters = emptyList())
            val plainHits = words.search(query, CANDIDATES, within).getOrThrow()
            val fallback = wordAndVectorHits(plain, live, plainHits, emptyList(), limit)
            // The reading stays on screen (what the filters were), with the documents the words found under it.
            if (fallback.isNotEmpty()) return NaturalResults(parsed, fallback, answerFrom(query, fallback))
        }

        val answer = if (text.isBlank()) null else answerFrom(text, hits)
        return NaturalResults(parsed, hits, answer)
    }

    /** The live documents, narrowed to [within] when a tag or folder filter is chosen. */
    private suspend fun liveDocuments(within: List<DocumentId>?): Map<String, DocumentEntity> {
        val all = documents.observeLive().first().associateBy { it.id }
        if (within == null) return all
        val scope = within.mapTo(HashSet()) { it.value }
        return all.filterKeys { it in scope }
    }

    /** A question that is only filters: every live document that meets them, newest first, each with its first page. */
    private suspend fun filterOnly(parsed: ParsedQuery, live: Map<String, DocumentEntity>, limit: Int): List<SearchHit> {
        val accepted = acceptedDocuments(parsed, live.values.toList(), limit)
        if (accepted.isEmpty()) return emptyList()
        // One query for the first pages of every accepted document, rather than one per document (library-organise #23).
        val firstPages = accepted.map { it.id }.chunked(IN_CLAUSE_LIMIT)
            .flatMap { pages.firstPages(it) }
            .associateBy { it.documentId }
        return accepted.mapNotNull { document ->
            val first = firstPages[document.id] ?: return@mapNotNull null
            SearchHit(
                pageId = first.id,
                documentId = document.id,
                title = document.title,
                snippet = "",
                rank = 0.0,
                matchedInTitle = false,
                source = SearchSource.FILTER,
                updatedAt = document.updatedAt,
            )
        }
    }

    /**
     * The documents of [candidates] that meet every filter, in the order given, up to [limit]. The text of a document is read only for
     * the ones that pass the filters that need no text, a chunk at a time, and only as far as [limit] needs (library-organise #12).
     */
    private suspend fun acceptedDocuments(parsed: ParsedQuery, candidates: List<DocumentEntity>, limit: Int): List<DocumentEntity> {
        if (!parsed.needsAmounts) return candidates.filter { parsed.accepts(subjectOf(it, emptyMap())) }.take(limit)
        val accepted = ArrayList<DocumentEntity>()
        for (chunk in textFreeMatches(parsed, candidates).chunked(IN_CLAUSE_LIMIT)) {
            val amounts = amountsOf(chunk)
            chunk.filterTo(accepted) { parsed.accepts(subjectOf(it, amounts)) }
            if (accepted.size >= limit) break
        }
        return accepted.take(limit)
    }

    /** The documents that pass every filter which reads no text. The amount filter, the only one that does, is left to the text read. */
    private fun textFreeMatches(parsed: ParsedQuery, candidates: List<DocumentEntity>): List<DocumentEntity> {
        val textFree = parsed.filters.filterNot { it is SearchFilter.AmountBetween }
        return candidates.filter { document -> textFree.all { it.matches(subjectOf(document, emptyMap())) } }
    }

    /** A question with words: the word and vector candidates, fused by rank, then filtered to the live documents. */
    private suspend fun wordAndVectorHits(
        parsed: ParsedQuery,
        live: Map<String, DocumentEntity>,
        wordHits: List<SearchHit>,
        vectorHits: List<VectorHit>,
        limit: Int,
    ): List<SearchHit> {
        val wordByPage = LinkedHashMap<String, SearchHit>()
        wordHits.forEach { wordByPage.putIfAbsent(it.pageId, it) }

        val firstVectorByPage = vectorHits.distinctBy { it.pageId }.associateBy { it.pageId }
        val vectorOnly = firstVectorByPage.keys.filter { it !in wordByPage }
        val positions: Map<String, PagePositionRow> = if (vectorOnly.isEmpty()) {
            emptyMap()
        } else {
            semanticDao.pagePositions(vectorOnly).associateBy { it.pageId }
        }
        val vectorByPage = LinkedHashMap<String, SearchHit>()
        for (pageId in vectorOnly) {
            val position = positions[pageId] ?: continue
            val document = live[position.documentId] ?: continue
            val chunkId = firstVectorByPage.getValue(pageId).chunkId
            val snippet = semanticDao.chunksOfPage(pageId).firstOrNull { it.id == chunkId }?.text ?: continue
            vectorByPage[pageId] = SearchHit(
                pageId = pageId,
                documentId = document.id,
                title = document.title,
                snippet = snippet.replace(WHITESPACE, " ").trim(),
                rank = 0.0,
                matchedInTitle = false,
                source = SearchSource.VECTOR,
                updatedAt = document.updatedAt,
            )
        }

        val fused = RankFusion.fuse(listOf(wordByPage.keys.toList(), firstVectorByPage.keys.toList()))
        val candidates = fused.mapNotNull { pageId -> wordByPage[pageId] ?: vectorByPage[pageId] }
            .filter { live.containsKey(it.documentId) }

        val amounts = if (parsed.needsAmounts) {
            amountsOf(textFreeMatches(parsed, candidates.mapNotNull { live[it.documentId] }.distinctBy { it.id }))
        } else {
            emptyMap()
        }
        return candidates
            .filter { hit -> live[hit.documentId]?.let { parsed.accepts(subjectOf(it, amounts)) } == true }
            .take(limit)
    }

    /**
     * The direct answer and citations from the best pages that have words. A filter-only hit has no words to cite, so it
     * is skipped here.
     */
    private suspend fun answerFrom(text: String, hits: List<SearchHit>): AnswerComposer.Answer? {
        val top = hits.filter { it.source != SearchSource.FILTER }.take(ANSWER_PASSAGES)
        if (top.isEmpty()) return null
        val ids = top.map { it.pageId }
        val bodies = semanticDao.textOfPages(ids).associate { it.pageId to it.text }
        val places = semanticDao.pagePositions(ids).associateBy { it.pageId }
        val passages = top.mapNotNull { hit ->
            val body = bodies[hit.pageId] ?: return@mapNotNull null
            AnswerComposer.Passage(
                pageId = hit.pageId,
                documentId = hit.documentId,
                title = hit.title,
                pageNumber = (places[hit.pageId]?.pageIndex ?: 0) + 1,
                text = body,
            )
        }
        return AnswerComposer.compose(text, passages)
    }

    /**
     * The amounts printed in the text of [documents]. Callers pass only the documents that pass the filters with no text, so the
     * text of a document that cannot match is never read.
     */
    private suspend fun amountsOf(documents: List<DocumentEntity>): Map<String, List<Double>> {
        val documentIds = documents.map { it.id }
        if (documentIds.isEmpty()) return emptyMap()
        return documentIds.chunked(IN_CLAUSE_LIMIT)
            .flatMap { semanticDao.textOfDocuments(it) }
            .groupBy({ it.documentId }, { it.text })
            .mapValues { (_, bodies) -> MoneyText.amountsIn(bodies.joinToString("\n")) }
    }

    private fun subjectOf(document: DocumentEntity, amounts: Map<String, List<Double>>): SearchSubject = SearchSubject(
        documentId = document.id,
        title = document.title,
        docType = DocumentType.fromId(document.docType),
        pinned = document.pinned,
        scannedOn = Instant.ofEpochMilli(document.createdAt).atZone(zone).toLocalDate(),
        amounts = amounts[document.id].orEmpty(),
    )

    /** Turns a failure inside the search into a result, except a cancellation, which must reach the caller. */
    private inline fun <T> guarded(block: () -> T): OsResult<T> = try {
        OsResult.success(block())
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: OsException) {
        OsResult.failure(failure.error)
    } catch (throwable: Throwable) {
        OsResult.failure(OsError.Failed("error_search_failed", throwable))
    }

    companion object {
        /** Word candidates read before filtering, so a narrow filter still has enough to choose from. */
        const val CANDIDATES: Int = 200

        /** Vector candidates read before fusing. */
        const val VECTOR_CANDIDATES: Int = 20

        /** How many of the best pages the answer may draw from. */
        const val ANSWER_PASSAGES: Int = 3

        /** Ids per `IN (...)` clause, well under SQLite's bound-variable limit. */
        const val IN_CLAUSE_LIMIT: Int = 400

        private val WHITESPACE = Regex("\\s+")
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsException
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.isPdfIndexId
import app.openscanner.core.data.document.pdfIndexId
import app.openscanner.core.data.document.pdfIndexPage
import app.openscanner.core.database.DocumentDao
import app.openscanner.core.database.DocumentEntity
import app.openscanner.core.database.PageDao
import app.openscanner.core.database.PagePositionRow
import app.openscanner.core.database.SemanticDao
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.DocumentType
import kotlinx.coroutines.CancellationException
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
 *    Only the candidates' documents are read, in one query a few hundred at a time (X7-019): a question with words never reads the
 *    whole library. A question that is only filters has the database select the documents that meet its type, pinned and date
 *    filters (R14b-C02); only the amount and exclusion filters read text, and only of those documents.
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
        val scope: Set<String>? = within?.mapTo(HashSet()) { it.value }

        // The candidates grow with the limit: a "Show more" past the candidate count would otherwise list no more than it did (A9-D04).
        // They grow by the per-document share too, so the first pages of several documents can fill the limit (A9b-D04).
        // A filter is applied after the words, so a question with filters reads a wider pool: a document the filter keeps can rank below
        // the first CANDIDATES word matches (a 2019 receipt among two hundred IKEA receipts) and would otherwise never be seen.
        val pool = if (parsed.hasFilters) FILTERED_CANDIDATES else CANDIDATES
        val candidates = maxOf(pool, limit * PER_DOCUMENT_FIRST)
        val wordHits: List<SearchHit> =
            if (text.isBlank()) emptyList() else words.search(text, candidates, within).getOrThrow()
        val vectorHits: List<VectorHit> =
            // Only chunks of documents that are live (and within a narrowed search) may take a place in the best candidates (A9c-D03).
            if (queryVector == null || text.isBlank()) {
                emptyList()
            } else {
                // The ids alone, read once per question: the vector search asks about every chunk it weighs.
                val liveIds = documents.liveIds().filterTo(HashSet()) { scope == null || it in scope }
                semantic.topK(queryVector, VECTOR_CANDIDATES) { documentId -> documentId in liveIds }
            }

        val hits: List<SearchHit> = if (text.isBlank()) {
            filterOnly(parsed, textFreeCandidates(parsed, scope, limit.takeUnless { parsed.needsText }), limit)
        } else {
            wordAndVectorHits(parsed, scope, wordHits, vectorHits, limit)
        }

        // A type word is read as a filter: "invoice" is the receipt type, "bill", "table", "book" and "photo" are types too. A document
        // of another type that holds the word is then left out ("table tennis" would miss a club letter typed as a document). So the
        // question is read a second time with each type word as plain words, the other filters still strict. The documents the
        // filtered reading finds come first, and the plain reading's documents follow them. A question whose only type words are plain
        // words ("Bill Smith") is answered by that second reading alone. A question whose only filters leave words out ("without IKEA")
        // has no type word and no second reading.
        val typeWords = parsed.filters.filterIsInstance<SearchFilter.OfType>().map { it.source }
        if (typeWords.isEmpty()) {
            val answer = if (text.isBlank()) null else answerFrom(text, hits)
            return NaturalResults(parsed, hits, answer)
        }
        val plainText = (typeWords + parsed.text).filter { it.isNotBlank() }.joinToString(" ")
        val plain = ParsedQuery(raw = query, text = plainText, filters = parsed.filters.filterNot { it is SearchFilter.OfType })
        val plainWordHits = words.search(plainText, candidates, within).getOrThrow()
        val plainHits = wordAndVectorHits(plain, scope, plainWordHits, vectorHits, limit)
        val union = spreadByDocument(hits + plainHits.filter { plainHit -> hits.none { it.pageId == plainHit.pageId } }, limit)

        // The answer is drawn from the filtered reading when it has documents, and from the plain words when only they do.
        val answer = if (hits.isNotEmpty()) {
            if (text.isBlank()) null else answerFrom(text, union)
        } else {
            answerFrom(plainText, union)
        }
        return NaturalResults(parsed, union, answer)
    }

    /**
     * The candidates of a question that is only filters: the live documents, narrowed to [scope], that meet the filters which read no text,
     * selected by the database (R14b-C02) rather than by reading the whole library. The SQL narrows to a superset (an unknown type, or a
     * scope too long to bind, is left to memory); [filterOnly] still applies every filter to what comes back. In the library's order,
     * pinned first and newest change first. [limit] is the most the caller can use, or null when the text filters still have to run.
     */
    private suspend fun textFreeCandidates(parsed: ParsedQuery, scope: Set<String>?, limit: Int? = null): List<DocumentEntity> {
        if (scope?.isEmpty() == true) return emptyList()
        val types = parsed.filters.filterIsInstance<SearchFilter.OfType>().map { it.type }.distinct()
        // Two different types cannot both hold for one document.
        if (types.size > 1) return emptyList()
        // fromId reads every unrecognised stored id as UNKNOWN, so an UNKNOWN filter is not one stored value: it is left to memory.
        val docType = types.singleOrNull()?.takeIf { it != DocumentType.UNKNOWN }?.id
        val dates = parsed.filters.filterIsInstance<SearchFilter.ScannedBetween>()
        val from: LocalDate? = dates.mapNotNull { it.from }.maxOrNull()
        val to: LocalDate? = dates.mapNotNull { it.to }.minOrNull()
        if (from != null && to != null && from.isAfter(to)) return emptyList()
        // Local start-of-day bounds in the zone subjectOf reads the creation date in; the end is exclusive, the day after [to].
        val fromMillis = from?.atStartOfDay(zone)?.toInstant()?.toEpochMilli()
        val untilMillis = to?.plusDays(1)?.atStartOfDay(zone)?.toInstant()?.toEpochMilli()
        val bindScope = scope != null && scope.size <= IN_CLAUSE_LIMIT
        val rows = documents.liveMatching(
            scoped = bindScope,
            scopeIds = if (bindScope) scope.orEmpty().toList() else emptyList(),
            filterFolder = false,
            folderIds = emptyList(),
            tagId = null,
            docType = docType,
            pinnedOnly = parsed.filters.any { it is SearchFilter.Pinned },
            fromMillis = fromMillis,
            untilMillis = untilMillis,
            limit = if (limit == null || (scope != null && !bindScope) || (docType == null && types.isNotEmpty())) Int.MAX_VALUE else limit,
        )
        return if (scope == null || bindScope) rows else rows.filter { it.id in scope }
    }

    /** The live documents among [ids], narrowed to [scope]: read a chunk at a time, so a search reads only the documents its hits name. */
    private suspend fun liveAmong(ids: Collection<String>, scope: Set<String>?): Map<String, DocumentEntity> {
        val wanted = ids.filter { scope == null || it in scope }.distinct()
        if (wanted.isEmpty()) return emptyMap()
        return wanted.chunked(IN_CLAUSE_LIMIT).flatMap { documents.liveByIds(it) }.associateBy { it.id }
    }

    /** A question that is only filters: every live document that meets them, newest first, each with its first page. */
    private suspend fun filterOnly(parsed: ParsedQuery, candidates: List<DocumentEntity>, limit: Int): List<SearchHit> {
        val accepted = acceptedDocuments(parsed, candidates, limit)
        if (accepted.isEmpty()) return emptyList()
        // One query for the first pages of every accepted document, rather than one per document (library-organise #23).
        val firstPages = accepted.map { it.id }.chunked(IN_CLAUSE_LIMIT)
            .flatMap { pages.firstPages(it) }
            .associateBy { it.documentId }
        return accepted.mapNotNull { document ->
            // A PDF document has no page rows: it is listed by its own search row, which opens it as the library does.
            val pageId = firstPages[document.id]?.id
                ?: pdfIndexId(DocumentId(document.id)).takeIf { document.kind == DocumentKind.PDF.name }
                ?: return@mapNotNull null
            SearchHit(
                pageId = pageId,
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
        if (!parsed.needsText) return candidates.filter { parsed.accepts(subjectOf(it, emptyMap())) }.take(limit)
        val accepted = ArrayList<DocumentEntity>()
        for (chunk in textFreeMatches(parsed, candidates).chunked(IN_CLAUSE_LIMIT)) {
            val facts = factsOf(chunk, parsed)
            chunk.filterTo(accepted) { parsed.accepts(subjectOf(it, facts)) }
            if (accepted.size >= limit) break
        }
        return accepted.take(limit)
    }

    /**
     * The documents that pass every filter which reads no text. The amount and exclusion filters, the only ones that do, are left to the
     * text read.
     */
    private fun textFreeMatches(parsed: ParsedQuery, candidates: List<DocumentEntity>): List<DocumentEntity> {
        val textFree = parsed.filters.filterNot { it.readsText }
        return candidates.filter { document -> textFree.all { it.matches(subjectOf(document, emptyMap())) } }
    }

    /** A question with words: the word and vector candidates, fused by rank, then filtered to the live documents. */
    private suspend fun wordAndVectorHits(
        parsed: ParsedQuery,
        scope: Set<String>?,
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
        // The documents the hits name, and only those (X7-019).
        val live = liveAmong(wordByPage.values.map { it.documentId } + positions.values.map { it.documentId }, scope)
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

        val facts = if (parsed.needsText) {
            factsOf(textFreeMatches(parsed, candidates.mapNotNull { live[it.documentId] }.distinctBy { it.id }), parsed)
        } else {
            emptyMap()
        }
        val accepted = candidates.filter { hit -> live[hit.documentId]?.let { parsed.accepts(subjectOf(it, facts)) } == true }
        return spreadByDocument(accepted, limit)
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
                // A PDF document's row names its page in its id (A9-D02); a scan's page is looked up.
                pageNumber = (places[hit.pageId]?.pageIndex ?: pdfIndexPage(hit.pageId).takeIf { isPdfIndexId(hit.pageId) } ?: 0) + 1,
                text = body,
            )
        }
        return AnswerComposer.compose(text, passages)
    }

    /**
     * What the text of each of [documents] says, for the filters that read it: the amounts printed in it, and which of the excluded
     * words its title or text holds. Callers pass only the documents that pass the filters with no text, so the text of a document that
     * cannot match is never read. Every document gets a fact, even one with no page text, so its title still counts for an exclusion.
     */
    private suspend fun factsOf(documents: List<DocumentEntity>, parsed: ParsedQuery): Map<String, TextFacts> {
        if (documents.isEmpty()) return emptyMap()
        val bodies: Map<String, List<String>> = documents.map { it.id }.chunked(IN_CLAUSE_LIMIT)
            .flatMap { semanticDao.textOfDocuments(it) }
            .groupBy({ it.documentId }, { it.text })
        val excluded: List<String> = parsed.filters.filterIsInstance<SearchFilter.Exclude>().map { WordText.fold(it.term) }
        return documents.associate { document ->
            val text = bodies[document.id].orEmpty().joinToString("\n")
            // The text is folded only when a word is left out: an amount-only question never pays for it.
            val foundWords: Set<String> = if (excluded.isEmpty()) {
                emptySet()
            } else {
                val folded = WordText.fold(document.title + "\n" + text)
                // Only where a word starts with the excluded word: "rent" is found in "rental", not in "current".
                excluded.filterTo(HashSet()) { WordText.startsAWord(folded, it) }
            }
            document.id to TextFacts(
                amounts = if (parsed.needsAmounts) MoneyText.amountsIn(text) else emptyList(),
                foundWords = foundWords,
            )
        }
    }

    private fun subjectOf(document: DocumentEntity, facts: Map<String, TextFacts>): SearchSubject {
        val read = facts[document.id]
        return SearchSubject(
            documentId = document.id,
            title = document.title,
            docType = DocumentType.fromId(document.docType),
            pinned = document.pinned,
            scannedOn = Instant.ofEpochMilli(document.createdAt).atZone(zone).toLocalDate(),
            amounts = read?.amounts.orEmpty(),
            foundWords = read?.foundWords,
        )
    }

    /** What the text of one document says, for the filters that read it: the amounts printed in it, and the excluded words it holds. */
    private class TextFacts(val amounts: List<Double>, val foundWords: Set<String>)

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

        /** Word candidates read before filtering when the question has filters, since a filter can keep a page the words rank far down. */
        const val FILTERED_CANDIDATES: Int = 500

        /** Vector candidates read before fusing. */
        const val VECTOR_CANDIDATES: Int = 20

        /** How many of the best pages the answer may draw from. */
        const val ANSWER_PASSAGES: Int = 3

        /**
         * How many pages of one document a result list takes before every other document has had as many (A9b-D04). The result list
         * shows this many under a document, and "N more pages" for the rest.
         */
        const val PER_DOCUMENT_FIRST: Int = 3

        /** Ids per `IN (...)` clause, well under SQLite's bound-variable limit. */
        const val IN_CLAUSE_LIMIT: Int = 400

        private val WHITESPACE = Regex("\\s+")
    }
}

/**
 * The first [limit] hits, with no document taking more than [NaturalSearch.PER_DOCUMENT_FIRST] of them before every other document has had
 * that many (A9b-D04): one long document cannot fill the list and leave the others out. The rest of its pages follow, in rank order, so
 * "N more pages" in the result list still has them. The hits given must already be in rank order.
 */
internal fun spreadByDocument(ranked: List<SearchHit>, limit: Int): List<SearchHit> {
    val taken = HashMap<String, Int>()
    val first = ArrayList<SearchHit>()
    val rest = ArrayList<SearchHit>()
    for (hit in ranked) {
        val count = (taken[hit.documentId] ?: 0) + 1
        taken[hit.documentId] = count
        if (count <= NaturalSearch.PER_DOCUMENT_FIRST) first += hit else rest += hit
    }
    return (first + rest).take(limit)
}

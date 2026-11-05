// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.withContext

/**
 * When two documents are the same document (FR-AI-016), read page by page.
 *
 * A page of one document matches a page of the other when their picture hashes are within [SAME_PAGE_DISTANCE] bits: a second scan
 * of one page differs by a few bits, a different page by about 32. Each page of the document is looked at against every page of the
 * other, so a reordered copy matches and so does a copy that was partly rescanned. Blank pages are left out, because every blank page
 * hashes alike and would make any two documents with blank pages look the same.
 *
 * Two documents are duplicates when at least [MATCHED_PAGES] of the larger page count matches and their text is at least [SAME_TEXT]
 * alike. The text check keeps two different letters on the same letterhead, which share their pictures' layout, from matching.
 */
object DuplicateRules {
    /** The most bits two pages may differ in and still be the same page, out of 64. */
    const val SAME_PAGE_DISTANCE: Int = 6

    /** The share of the larger document's pages that must match. */
    const val MATCHED_PAGES: Float = 0.6f

    /** The text share that the two documents must reach. */
    const val SAME_TEXT: Float = 0.5f

    /** How many pages of [mine] have a matching page in [theirs]. */
    fun matchedPages(mine: List<Long>, theirs: List<Long>): Int =
        mine.count { a -> theirs.any { b -> PerceptualHash.distance(a, b) <= SAME_PAGE_DISTANCE } }

    /** The larger of the two page counts: the denominator a match is judged against. */
    fun comparedPages(mine: List<Long>, theirs: List<Long>): Int = maxOf(mine.size, theirs.size)

    fun isDuplicate(matchedFraction: Float, textSimilarity: Float): Boolean =
        matchedFraction >= MATCHED_PAGES && textSimilarity >= SAME_TEXT
}

/**
 * The read side of the proactive features (M6 6.3): the page-set report, the duplicates, the documents that are "See also", and
 * the link chain. Everything here is worked out from what the store holds and the text the caller gives; nothing is written and
 * nothing is scheduled.
 *
 * [withWords] answers "which documents have these words": the app passes the full-text index (FR-SRCH-001), so "See also" by
 * similar text costs a search, not a scan of every document.
 */
class ProactiveInsights(
    private val store: ProactiveStore,
    private val dispatchers: AppDispatchers,
    private val withWords: suspend (String) -> Set<DocumentId>,
) {
    /** The page-set report of [documentId], given each page's recognised text in page order. */
    suspend fun pageSet(documentId: DocumentId, pageTexts: List<String>): PageSetReport {
        val base = PageNumbers.check(pageTexts.map { PageNumbers.readFrom(it) })
        val blank = store.fingerprintsOf(documentId).filter { it.blank && it.pageIndex >= 0 }.map { it.pageIndex }.sorted()
        return base.copy(blankPages = blank)
    }

    /**
     * The documents that are duplicates of [documentId], page by page (see [DuplicateRules]). Every page is compared, so a reordered
     * or partly rescanned copy is found. The text is read only for the documents whose pages already match enough, so a large library
     * costs a comparison of hashes for each document and a text read for the few that look alike.
     */
    suspend fun duplicatesOf(documentId: DocumentId): List<DuplicateMatch> = withContext(dispatchers.default) {
        // The page comparisons and the word matching are CPU work over the whole library, so they run on the default dispatcher, not on
        // the caller's Main (document-review #4).
        val mine = store.fingerprintsOf(documentId).filterNot { it.blank }.sortedBy { it.pageIndex }.map { it.dhash }
        if (mine.isEmpty()) return@withContext emptyList()
        val close = store.pageHashesExcept(documentId).mapNotNull { (other, theirs) ->
            val matched = DuplicateRules.matchedPages(mine, theirs)
            val compared = DuplicateRules.comparedPages(mine, theirs)
            if (matched.toFloat() / compared < DuplicateRules.MATCHED_PAGES) null else Triple(other, matched, compared)
        }
        if (close.isEmpty()) return@withContext emptyList()
        val myWords = TextSimilarity.tokens(store.pageTextOf(documentId))
        close.mapNotNull { (other, matched, compared) ->
            val similarity = TextSimilarity.jaccard(myWords, TextSimilarity.tokens(store.pageTextOf(other)))
            if (DuplicateRules.isDuplicate(matched.toFloat() / compared, similarity)) {
                DuplicateMatch(documentId = other, matchedPages = matched, comparedPages = compared, textSimilarity = similarity)
            } else {
                null
            }
        }.sortedWith(compareByDescending<DuplicateMatch> { it.matchedFraction }.thenByDescending { it.textSimilarity })
    }

    /**
     * The documents that are "See also" for [documentId]: those that share one of its reference numbers, those with the same
     * [issuer], and those that contain the same distinctive words (FR-AI-015). Ranked by [RelatedRules].
     */
    suspend fun relatedOf(documentId: DocumentId, issuer: String?, limit: Int = RelatedRules.DEFAULT_LIMIT): List<RelatedMatch> =
        withContext(dispatchers.default) {
            val matches = LinkedHashMap<DocumentId, MutableSet<RelatedReason>>()
            fun mark(ids: Collection<DocumentId>, reason: RelatedReason) {
                ids.forEach { other -> if (other != documentId) matches.getOrPut(other) { mutableSetOf() } += reason }
            }
            mark(store.documentsWithReferences(store.referencesOf(documentId), documentId), RelatedReason.SHARED_REFERENCE)
            if (!issuer.isNullOrBlank()) mark(store.documentsWithIssuer(issuer, documentId), RelatedReason.SAME_ISSUER)
            // The distinctive words are picked out of the text on the default dispatcher (document-review #4).
            val words = TextSimilarity.distinctive(store.pageTextOf(documentId), SIMILARITY_WORDS)
            if (words.size >= MIN_SIMILARITY_WORDS) mark(withWords(words.joinToString(" ")), RelatedReason.SIMILAR_WORDS)
            RelatedRules.rank(matches, limit)
        }

    /**
     * The documents linked to [start], by the links the person made, as a chain: first [start] itself, then the documents one link
     * away, then those two links away, and so on to [MAX_CHAIN_DEPTH]. A link is followed in either direction, and each document
     * appears once, at the first depth it is reached.
     */
    suspend fun chainOf(start: DocumentId): List<ChainStep> {
        val steps = mutableListOf(ChainStep(documentId = start, depth = 0, kind = null, forward = true))
        val seen = hashSetOf(start)
        val queue = ArrayDeque<Pair<DocumentId, Int>>()
        queue.addLast(start to 0)
        while (queue.isNotEmpty()) {
            val (current, depth) = queue.removeFirst()
            if (depth >= MAX_CHAIN_DEPTH) continue
            for (link in store.linksOf(current)) {
                val forward = link.from == current
                val next = if (forward) link.to else link.from
                if (!seen.add(next)) continue
                steps += ChainStep(documentId = next, depth = depth + 1, kind = link.kind, forward = forward)
                queue.addLast(next to depth + 1)
            }
        }
        return steps
    }

    /**
     * The whole report for [documentId]: its page set, duplicates and related documents. A duplicate is not listed again as "See
     * also": it is already named, as the stronger finding.
     */
    suspend fun report(documentId: DocumentId, pageTexts: List<String>, issuer: String?): DocumentReport {
        val duplicates = duplicatesOf(documentId)
        val copies = duplicates.mapTo(HashSet()) { it.documentId }
        return DocumentReport(
            pageSet = pageSet(documentId, pageTexts),
            duplicates = duplicates,
            related = relatedOf(documentId, issuer).filterNot { it.documentId in copies },
        )
    }

    companion object {
        /** The most words of a document's text that are searched for to find similar documents. */
        const val SIMILARITY_WORDS: Int = 3

        /** Fewer distinctive words than this and the text says too little to search by. */
        const val MIN_SIMILARITY_WORDS: Int = 2

        /** How many links away a chain is followed. */
        const val MAX_CHAIN_DEPTH: Int = 4
    }
}

/** Ranks the documents that are "See also" by the reasons they share with the document (FR-AI-015). */
object RelatedRules {
    const val DEFAULT_LIMIT: Int = 5

    /** How much each reason is worth. A shared reference number is the strongest evidence; similar words the weakest. */
    fun weight(reason: RelatedReason): Int = when (reason) {
        RelatedReason.SHARED_REFERENCE -> 3
        RelatedReason.SAME_ISSUER -> 2
        RelatedReason.SIMILAR_WORDS -> 1
    }

    /** The [limit] best matches: most weight first, then by id so the order is the same every time. */
    fun rank(matches: Map<DocumentId, Set<RelatedReason>>, limit: Int = DEFAULT_LIMIT): List<RelatedMatch> =
        matches.map { (id, reasons) -> RelatedMatch(documentId = id, reasons = reasons, score = reasons.sumOf { weight(it) }) }
            .sortedWith(compareByDescending<RelatedMatch> { it.score }.thenBy { it.documentId.value })
            .take(limit)
}

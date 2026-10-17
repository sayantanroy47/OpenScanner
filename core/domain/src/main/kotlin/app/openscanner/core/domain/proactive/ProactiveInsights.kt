// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

import app.openscanner.core.model.DocumentId

/** When two documents' first pages and texts are close enough to be the same document (FR-AI-016). */
object DuplicateRules {
    /** The most bits two first pages may differ in and still be looked at as duplicates, out of 64. */
    const val VISUAL_DISTANCE: Int = 10

    /** The most bits that count as the same page: a second scan of one page differs by a few bits, a different page by about 32. */
    const val SAME_PAGE_DISTANCE: Int = 6

    /** The text share that makes two documents the same when their pages look alike. */
    const val SAME_TEXT: Float = 0.5f

    /** The text share that makes two documents the same when their pages look nearly identical. */
    const val NEAR_TEXT: Float = 0.8f

    /**
     * Duplicate when the pages look the same and the text is at least half shared, or when the pages look alike and the text is
     * nearly identical. Neither the picture nor the text alone is enough: two different letters on the same letterhead look alike
     * and share a few words; two scans of the same letter share every word but may be photographed differently.
     */
    fun isDuplicate(hashDistance: Int, textSimilarity: Float): Boolean =
        (hashDistance <= SAME_PAGE_DISTANCE && textSimilarity >= SAME_TEXT) ||
            (hashDistance <= VISUAL_DISTANCE && textSimilarity >= NEAR_TEXT)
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
    private val withWords: suspend (String) -> Set<DocumentId>,
) {
    /** The page-set report of [documentId], given each page's recognised text in page order. */
    suspend fun pageSet(documentId: DocumentId, pageTexts: List<String>): PageSetReport {
        val base = PageNumbers.check(pageTexts.map { PageNumbers.readFrom(it) })
        val blank = store.fingerprintsOf(documentId).filter { it.blank }.map { it.pageIndex }.sorted()
        return base.copy(blankPages = blank)
    }

    /**
     * The documents that look like [documentId] at the first page and read like it. Only documents with a first-page hash close
     * enough are read as text, so a large library costs one comparison per document and a text read for the few that look alike.
     */
    suspend fun duplicatesOf(documentId: DocumentId): List<DuplicateMatch> {
        val mine = store.fingerprintsOf(documentId).minByOrNull { it.pageIndex }?.dhash ?: return emptyList()
        val myWords = TextSimilarity.tokens(store.pageTextOf(documentId))
        return store.firstPageHashesExcept(documentId).mapNotNull { (other, hash) ->
            val distance = PerceptualHash.distance(mine, hash)
            if (distance > DuplicateRules.VISUAL_DISTANCE) return@mapNotNull null
            val similarity = TextSimilarity.jaccard(myWords, TextSimilarity.tokens(store.pageTextOf(other)))
            if (DuplicateRules.isDuplicate(distance, similarity)) {
                DuplicateMatch(documentId = other, hashDistance = distance, textSimilarity = similarity)
            } else {
                null
            }
        }.sortedWith(compareByDescending<DuplicateMatch> { it.textSimilarity }.thenBy { it.hashDistance })
    }

    /**
     * The documents that are "See also" for [documentId]: those that share one of its reference numbers, those with the same
     * [issuer], and those that contain the same distinctive words (FR-AI-015). Ranked by [RelatedRules].
     */
    suspend fun relatedOf(documentId: DocumentId, issuer: String?, limit: Int = RelatedRules.DEFAULT_LIMIT): List<RelatedMatch> {
        val matches = LinkedHashMap<DocumentId, MutableSet<RelatedReason>>()
        fun mark(ids: Collection<DocumentId>, reason: RelatedReason) {
            ids.forEach { other -> if (other != documentId) matches.getOrPut(other) { mutableSetOf() } += reason }
        }
        mark(store.documentsWithReferences(store.referencesOf(documentId), documentId), RelatedReason.SHARED_REFERENCE)
        if (!issuer.isNullOrBlank()) mark(store.documentsWithIssuer(issuer, documentId), RelatedReason.SAME_ISSUER)
        val words = TextSimilarity.distinctive(store.pageTextOf(documentId), SIMILARITY_WORDS)
        if (words.size >= MIN_SIMILARITY_WORDS) mark(withWords(words.joinToString(" ")), RelatedReason.SIMILAR_WORDS)
        return RelatedRules.rank(matches, limit)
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

    /** The whole report for [documentId]: its page set, duplicates and related documents. */
    suspend fun report(documentId: DocumentId, pageTexts: List<String>, issuer: String?): DocumentReport =
        DocumentReport(
            pageSet = pageSet(documentId, pageTexts),
            duplicates = duplicatesOf(documentId),
            related = relatedOf(documentId, issuer),
        )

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

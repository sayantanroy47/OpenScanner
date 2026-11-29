// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.model.findAllIn
import java.text.Normalizer

/**
 * Answers a question in plain words from the pages that matched it, and says where it came from (M6 6.4, FR-AI-014).
 *
 * This is extractive, not generative: the answer is a sentence the page already contains, chosen because it holds the
 * most of the question's words. No model writes it, so it cannot say anything the page does not say, and every answer
 * carries the page it came from. A generative answer is phase 9.2's, behind the gateway.
 */
object AnswerComposer {
    /** One page that matched, with the text the answer may be drawn from. [pageNumber] is 1-based, as a reader counts. */
    data class Passage(
        val pageId: String,
        val documentId: String,
        val title: String,
        val pageNumber: Int,
        val text: String,
    )

    /** Where a piece of the answer is found: the page, and the words around it. */
    data class Citation(
        val pageId: String,
        val documentId: String,
        val title: String,
        val pageNumber: Int,
        val snippet: String,
    )

    /** The sentence that best answers the question, and the citation of the page it is on. */
    data class DirectAnswer(
        val sentence: String,
        val citation: Citation,
    )

    /**
     * @param direct the best sentence, or null when no matched page contains any word of the question.
     * @param citations one per matched page, in the order the pages were given, so the first is the best-ranked page.
     */
    data class Answer(
        val direct: DirectAnswer?,
        val citations: List<Citation>,
    )

    /** Longest sentence shown in full; a longer one is cut and marked, so a result row stays one readable block. */
    const val MAX_SENTENCE_CHARS: Int = 240

    /**
     * Composes the answer to [question] from [passages], given best first.
     *
     * @param maxCitations how many pages to cite at most.
     */
    fun compose(question: String, passages: List<Passage>, maxCitations: Int = DEFAULT_CITATIONS): Answer {
        val terms = termsOf(question)
        val ranked = passages.map { passage -> passage to bestSentence(terms, passage.text) }
        val citations = ranked.take(maxCitations).map { (passage, best) ->
            Citation(
                pageId = passage.pageId,
                documentId = passage.documentId,
                title = passage.title,
                pageNumber = passage.pageNumber,
                snippet = best?.let { trim(it.sentence) } ?: leadingSnippet(passage.text),
            )
        }
        // The first page that holds a sentence with a question word is the answer. Ties go to the better-ranked page.
        val direct = ranked.firstNotNullOfOrNull { (passage, best) ->
            best?.let { found ->
                DirectAnswer(
                    sentence = trim(found.sentence),
                    citation = Citation(
                        pageId = passage.pageId,
                        documentId = passage.documentId,
                        title = passage.title,
                        pageNumber = passage.pageNumber,
                        snippet = trim(found.sentence),
                    ),
                )
            }
        }
        return Answer(direct = direct, citations = citations)
    }

    /**
     * The question's content words, folded for comparison: without the very short ones and without the words every question has
     * ("when", "does", "my"), which match almost any sentence and so would answer with one that is about nothing the person asked.
     */
    internal fun termsOf(question: String): List<String> = wordsOf(fold(question))
        .filter { it.length >= MIN_TERM_LENGTH && it !in STOP_WORDS }
        .distinct()

    /**
     * The words of folded text. A run of Han, kana or Thai has no spaces, so a run of it is cut into overlapping pairs of
     * characters: a question "发票金额" then finds a sentence that holds "金额" (A9d). Other scripts split on spaces and punctuation.
     */
    private fun wordsOf(folded: String): List<String> = folded.split(NON_WORD).flatMap { run ->
        val words = mutableListOf<String>()
        var last = 0
        for (cjk in CJK_RUN.findAllIn(run)) {
            if (cjk.range.first > last) words += run.substring(last, cjk.range.first)
            words += pairsOf(cjk.value)
            last = cjk.range.last + 1
        }
        if (last < run.length) words += run.substring(last)
        words.filter { it.isNotEmpty() }
    }

    private fun pairsOf(run: String): List<String> {
        val points = run.codePoints().toArray()
        if (points.size < 2) return listOf(run)
        return (0 until points.size - 1).map { String(points, it, 2) }
    }

    private class Found(val sentence: String, val score: Int)

    /**
     * The sentence holding the most distinct question words, or null when it holds none. A word counts only as a whole word of the
     * sentence: "does" must not match "dozen", or "the" match "their". The earliest sentence wins a tie.
     */
    private fun bestSentence(terms: List<String>, text: String): Found? {
        if (terms.isEmpty()) return null
        var best: Found? = null
        for (sentence in sentencesOf(text)) {
            val words = wordsOf(fold(sentence)).toHashSet()
            val score = terms.count { it in words }
            if (score > 0 && (best == null || score > best.score)) best = Found(sentence, score)
        }
        return best
    }

    private fun sentencesOf(text: String): List<String> = text
        .split(SENTENCE_BREAK)
        .map { it.trim() }
        .filter { it.isNotEmpty() }

    private fun leadingSnippet(text: String): String {
        val flat = text.trim().replace(WHITESPACE, " ")
        return trim(flat)
    }

    private fun trim(sentence: String): String {
        val flat = sentence.replace(WHITESPACE, " ").trim()
        if (flat.length <= MAX_SENTENCE_CHARS) return flat
        // A cut never falls between the two halves of a character outside the basic plane (an emoji), which would leave a broken one.
        var end = MAX_SENTENCE_CHARS - 1
        if (Character.isHighSurrogate(flat[end - 1])) end--
        return flat.substring(0, end).trimEnd() + "…"
    }

    /** Lower case, accents removed, so "Résumé" and "resume" compare equal, as they do in the full-text index. */
    internal fun fold(text: String): String =
        Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(MARKS, "")

    private const val DEFAULT_CITATIONS = 3
    private const val MIN_TERM_LENGTH = 2

    /** The folded words a question is made of without saying what it is about. */
    private val STOP_WORDS = setOf(
        "all", "am", "an", "and", "any", "are", "as", "at", "be", "been", "being", "but", "by", "can", "could", "did", "do", "does",
        "doing", "done", "from", "had", "has", "have", "how", "if", "in", "into", "is", "it", "its", "may", "me", "more", "most",
        "my", "not", "of", "on", "or", "our", "should", "so", "than", "that", "the", "their", "them", "then", "there", "these",
        "they", "this", "those", "to", "us", "was", "we", "were", "what", "when", "where", "which", "who", "whom", "whose", "why",
        "will", "with", "would", "you", "your",
    )
    /** Only the combining accents of Latin, Greek and Cyrillic are removed. A vowel sign of Devanagari or Thai is part of its word. */
    private val MARKS = Regex("[\\u0300-\\u036F]+")
    private val NON_WORD = Regex("[^\\p{L}\\p{N}\\p{M}]+")
    private val CJK_RUN = Regex("[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsThai}]+")
    private val SENTENCE_BREAK = Regex("(?<=[.!?])\\s+|(?<=[。！？])\\s*|\\n+")
    private val WHITESPACE = Regex("\\s+")
}

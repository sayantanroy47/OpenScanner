// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/** What the person typed into the search field, and the two options FR-VWR-004 names. */
data class SearchQuery(
    val text: String,
    val caseSensitive: Boolean = false,
    val wholeWord: Boolean = false,
)

/** One match: the page, the boxes it covers (one per line), and a few words around it for the hit list. */
data class SearchHit(
    val page: Int,
    val rects: List<PdfRect>,
    val excerpt: String,
)

/**
 * Searches the document one page at a time and streams each hit as its page is read (FR-VWR-004: results stream in while the
 * search runs).
 *
 * The flow reads a page, emits its hits, then reads the next. Cancelling the collector stops it before the next page is read,
 * so a search left behind costs at most the page in progress. Pages are read in order, so hits arrive in document order. The
 * matching runs in the collector's context, so a collector on the main thread moves it off (`flowOn`, or matching each page with
 * [PdfTextMatcher] on a background dispatcher): over a long document it is too much work for a frame.
 */
fun PdfDocument.search(query: SearchQuery): Flow<SearchHit> {
    val matcher = PdfTextMatcher(query)
    return flow {
        if (!matcher.hasNeedle) return@flow
        for (page in 0 until pageCount) {
            currentCoroutineContext().ensureActive()
            val text = pageText(page)
            for (match in matcher.find(text)) {
                emit(SearchHit(page = page, rects = match.rects, excerpt = match.excerpt))
            }
        }
    }
}

/**
 * Finds a query in one page's characters.
 *
 * Whitespace is one kind of character here: a run of spaces, tabs, line breaks or no-break spaces matches any other run, and
 * a query's leading and trailing whitespace is ignored. Case is folded unless [SearchQuery.caseSensitive]. With
 * [SearchQuery.wholeWord] a match must not touch a letter or a digit on either side. Matches do not overlap.
 */
class PdfTextMatcher(query: SearchQuery) {
    private val caseSensitive = query.caseSensitive
    private val wholeWord = query.wholeWord
    private val needle: IntArray = fold(query.text.codePoints().toArray(), caseSensitive).chars
        .let { trimSpaces(it) }

    /** False when the query is blank, in which case nothing matches. */
    val hasNeedle: Boolean get() = needle.isNotEmpty()

    fun find(text: PdfPageText): List<PageMatch> {
        if (!hasNeedle || text.size == 0) return emptyList()
        val folded = fold(text.codePoints, caseSensitive)
        val chars = folded.chars
        val matches = mutableListOf<PageMatch>()
        var i = 0
        while (i + needle.size <= chars.size) {
            val end = i + needle.size
            if (regionMatches(chars, i) && (!wholeWord || (boundaryBefore(chars, i) && boundaryAfter(chars, end)))) {
                val first = folded.origin[i]
                val last = folded.origin[end - 1]
                matches += PageMatch(
                    rects = boxesOf(text, first, last),
                    excerpt = excerptOf(text, first, last),
                    start = first,
                    end = last + 1,
                )
                i = end
            } else {
                i++
            }
        }
        return matches
    }

    /** One match on a page: [start] and [end] are character indices (end exclusive) in the page's text. */
    data class PageMatch(
        val rects: List<PdfRect>,
        val excerpt: String,
        val start: Int,
        val end: Int,
    )

    private class Folded(val chars: IntArray, val origin: IntArray)

    private fun regionMatches(chars: IntArray, at: Int): Boolean {
        for (k in needle.indices) if (chars[at + k] != needle[k]) return false
        return true
    }

    private fun boundaryBefore(chars: IntArray, at: Int): Boolean = at == 0 || !isWordCharacter(chars[at - 1])

    private fun boundaryAfter(chars: IntArray, end: Int): Boolean = end == chars.size || !isWordCharacter(chars[end])

    /** The boxes of characters [first]..[last], grouped into one rectangle per line. */
    private fun boxesOf(text: PdfPageText, first: Int, last: Int): List<PdfRect> {
        val rects = mutableListOf<PdfRect>()
        var current: PdfRect? = null
        for (j in first..last) {
            if (text.codePoints[j] == PdfPageText.NEWLINE) continue
            val box = text.box(j)
            if (box.isEmpty) continue
            val open = current
            if (open == null || !sameLine(open, box)) {
                if (open != null) rects += open
                current = box
            } else {
                current = PdfRect(
                    left = minOf(open.left, box.left),
                    top = minOf(open.top, box.top),
                    right = maxOf(open.right, box.right),
                    bottom = maxOf(open.bottom, box.bottom),
                )
            }
        }
        current?.let { rects += it }
        return rects
    }

    private fun excerptOf(text: PdfPageText, first: Int, last: Int): String {
        val from = maxOf(0, first - EXCERPT_CONTEXT)
        val to = minOf(text.size - 1, last + EXCERPT_CONTEXT)
        val out = StringBuilder()
        if (from > 0) out.append(ELLIPSIS)
        for (j in from..to) {
            val cp = text.codePoints[j]
            out.appendCodePoint(if (cp == PdfPageText.NEWLINE) SPACE else cp)
        }
        if (to < text.size - 1) out.append(ELLIPSIS)
        return out.toString().replace(Regex("\\s+"), " ").trim()
    }

    private companion object {
        const val SPACE = ' '.code
        const val EXCERPT_CONTEXT = 24
        const val ELLIPSIS = "…"

        fun isSpace(cp: Int): Boolean =
            cp == PdfPageText.NEWLINE || Character.isWhitespace(cp) || Character.isSpaceChar(cp)

        fun isWordCharacter(cp: Int): Boolean = Character.isLetterOrDigit(cp)

        /** Whitespace runs become one space, case is folded when asked for, and each folded character keeps its origin. */
        private fun fold(codePoints: IntArray, caseSensitive: Boolean): Folded {
            val chars = IntArray(codePoints.size)
            val origin = IntArray(codePoints.size)
            var n = 0
            for ((index, cp) in codePoints.withIndex()) {
                if (isSpace(cp)) {
                    if (n > 0 && chars[n - 1] == SPACE) continue
                    chars[n] = SPACE
                } else {
                    chars[n] = if (caseSensitive) cp else Character.toLowerCase(cp)
                }
                origin[n] = index
                n++
            }
            return Folded(chars.copyOf(n), origin.copyOf(n))
        }

        fun trimSpaces(chars: IntArray): IntArray {
            var from = 0
            var to = chars.size
            while (from < to && chars[from] == SPACE) from++
            while (to > from && chars[to - 1] == SPACE) to--
            return chars.copyOfRange(from, to)
        }

        fun sameLine(a: PdfRect, b: PdfRect): Boolean {
            val centreA = (a.top + a.bottom) / 2f
            val centreB = (b.top + b.bottom) / 2f
            return kotlin.math.abs(centreA - centreB) < minOf(a.height, b.height) / 2f
        }
    }
}

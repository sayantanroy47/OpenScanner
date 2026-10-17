// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.viewer

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.text.Normalizer
import java.util.regex.Pattern

/**
 * The advanced search of FR-VWR-016: a regular expression, optionally ignoring case and diacritics, across the pages.
 *
 * The plain search ([search]) matches words as typed. This one matches a Java regular expression over each page's characters in
 * reading order, so `colou?r`, `\d{4}-\d{2}` or `^Invoice` all work. A pattern that does not compile is reported by [compile]
 * rather than thrown from the flow, so the search field can say so while it is typed.
 */
data class RegexQuery(
    val pattern: String,
    val caseSensitive: Boolean = false,
    /** When set, `é` matches `e`, `ö` matches `o`, and so on, on both sides of the match. */
    val ignoreDiacritics: Boolean = false,
) {
    /** The compiled pattern, or the reason it does not compile (a message for the person). */
    fun compile(): Result<Pattern> = runCatching {
        var flags = Pattern.UNICODE_CHARACTER_CLASS
        if (!caseSensitive) flags = flags or Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
        Pattern.compile(foldDiacritics(pattern, ignoreDiacritics), flags)
    }

    companion object {
        /** Strips the combining marks of [text] when [enabled]; characters that have no decomposition are kept. */
        internal fun foldDiacritics(text: String, enabled: Boolean): String =
            if (!enabled) text else Normalizer.normalize(text, Normalizer.Form.NFD).replace(COMBINING, "")

        private val COMBINING = Regex("\\p{M}+")
    }
}

/**
 * Searches the document page by page and streams each hit as its page is read, like [search]. A pattern that does not compile
 * yields no hits; the caller checks [RegexQuery.compile] first to say why.
 *
 * A match may not be empty: a pattern that matches nothing (`a*`) would otherwise report a hit on every character.
 */
fun PdfDocument.searchRegex(query: RegexQuery): Flow<SearchHit> = flow {
    val pattern = query.compile().getOrNull() ?: return@flow
    for (page in 0 until pageCount) {
        currentCoroutineContext().ensureActive()
        val text = pageText(page)
        if (text.size == 0) continue
        val folded = Folded.of(text, ignoreCase = !query.caseSensitive, ignoreDiacritics = query.ignoreDiacritics)
        val matcher = pattern.matcher(folded.text)
        while (matcher.find()) {
            if (matcher.end() == matcher.start()) continue
            val first = folded.origin[matcher.start()]
            val last = folded.origin[matcher.end() - 1]
            emit(SearchHit(page = page, rects = rectsOf(text, first, last), excerpt = excerptOf(text, first, last)))
        }
    }
}

/**
 * A page's characters as one string, with each UTF-16 unit of that string pointing back at the page character it came from.
 * Newlines become spaces, so a match can run across a line break. Diacritics are removed when asked, and the removal keeps the
 * origin of the base letter.
 */
private class Folded(val text: String, val origin: IntArray) {
    companion object {
        fun of(page: PdfPageText, ignoreCase: Boolean, ignoreDiacritics: Boolean): Folded {
            val out = StringBuilder(page.size)
            val origin = ArrayList<Int>(page.size)
            for (index in 0 until page.size) {
                val code = page.codePoints[index]
                val piece = if (code == PdfPageText.NEWLINE) " " else String(Character.toChars(code))
                val base = if (ignoreDiacritics) Normalizer.normalize(piece, Normalizer.Form.NFD) else piece
                for (ch in base) {
                    if (ignoreDiacritics && Character.getType(ch) == Character.NON_SPACING_MARK.toInt()) continue
                    val mapped = if (ignoreCase) Character.toLowerCase(ch) else ch
                    out.append(mapped)
                    origin += index
                }
            }
            return Folded(out.toString(), origin.toIntArray())
        }
    }
}

/** The boxes of characters [first]..[last], one rectangle per line, as the plain search draws them. */
private fun rectsOf(text: PdfPageText, first: Int, last: Int): List<PdfRect> {
    val rects = ArrayList<PdfRect>()
    var current: PdfRect? = null
    for (index in first..last) {
        if (text.codePoints[index] == PdfPageText.NEWLINE) continue
        val box = text.box(index)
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

/** Up to a few words either side of a match, with line breaks as spaces, for the hit list. */
private fun excerptOf(text: PdfPageText, first: Int, last: Int): String {
    val from = maxOf(0, first - EXCERPT_CONTEXT)
    val to = minOf(text.size - 1, last + EXCERPT_CONTEXT)
    val out = StringBuilder()
    for (index in from..to) {
        val code = text.codePoints[index]
        out.appendCodePoint(if (code == PdfPageText.NEWLINE) ' '.code else code)
    }
    return out.toString().replace(Regex("\\s+"), " ").trim()
}

private fun sameLine(a: PdfRect, b: PdfRect): Boolean {
    val centreA = (a.top + a.bottom) / 2f
    val centreB = (b.top + b.bottom) / 2f
    return kotlin.math.abs(centreA - centreB) < minOf(a.height, b.height) / 2f
}

private const val EXCERPT_CONTEXT = 24

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

/** The result of reading a page range the user typed. */
sealed interface PageSelection {
    /** The zero-based pages of each comma-separated item, in the order typed. */
    data class Parsed(val groups: List<List<Int>>) : PageSelection {
        /** Every selected page once, in the order first typed. */
        fun flattened(): List<Int> = groups.flatten().distinct()
    }

    /** The text is not a page range; [reasonKey] names why, for the screen to explain. */
    data class Invalid(val reasonKey: String) : PageSelection
}

/**
 * Reads page ranges as people write them (FR-PDF-003): "1-3, 5, 8-10", one-based, with a range allowed to run backwards.
 *
 * Every item must lie inside the document. An empty or malformed range is refused rather than guessed at, because a split
 * that quietly drops pages is worse than one that asks again.
 */
object PageRanges {
    fun parse(text: String, pageCount: Int): PageSelection {
        // A range copied from a document often has an en or em dash, which reads the same as a hyphen.
        val items = text.replace('–', '-').replace('—', '-').split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (items.isEmpty()) return PageSelection.Invalid(REASON_EMPTY)
        val groups = ArrayList<List<Int>>(items.size)
        for (item in items) {
            val bounds = item.split('-').map { it.trim() }
            if (bounds.size > 2) return PageSelection.Invalid(REASON_MALFORMED)
            val first = bounds[0].toIntOrNull() ?: return PageSelection.Invalid(REASON_MALFORMED)
            val last = if (bounds.size == 2) bounds[1].toIntOrNull() ?: return PageSelection.Invalid(REASON_MALFORMED) else first
            val from = minOf(first, last)
            val to = maxOf(first, last)
            if (from < 1 || to > pageCount) return PageSelection.Invalid(REASON_OUTSIDE)
            groups += (from..to).map { it - 1 }
        }
        return PageSelection.Parsed(groups)
    }

    const val REASON_EMPTY = "pdf_range_empty"
    const val REASON_MALFORMED = "pdf_range_invalid"
    const val REASON_OUTSIDE = "pdf_range_outside"
}

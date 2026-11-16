// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

/**
 * Reads the page selection the workbench takes (FR-PDF-009): "1-3,7,odd,even,last". Each comma-separated item is one of
 *
 * - a page number, one-based (`7`);
 * - a range, which may run backwards and may end at `last` (`1-3`, `5-last`, `9-2`);
 * - a keyword: `all`, `odd` (pages 1, 3, 5 ...), `even` (2, 4, 6 ...), `first` or `last`.
 *
 * The result keeps the order typed and drops a page that is named twice. A selection that names a page the file does not have is
 * refused rather than trimmed, because a result that silently loses pages is worse than one that asks again.
 */
object WorkbenchRange {
    /** The outcome of [parse]. */
    sealed interface Result {
        /** The zero-based pages selected, in the order typed, each once. */
        data class Pages(val indices: List<Int>) : Result

        /** The text is not a selection; [reasonKey] names why, for the screen to explain. */
        data class Invalid(val reasonKey: String) : Result
    }

    fun parse(text: String, pageCount: Int): Result {
        // A range copied from a document often has an en or em dash, which reads the same as a hyphen.
        val items = text.replace('–', '-').replace('—', '-').split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (items.isEmpty()) return Result.Invalid(REASON_EMPTY)
        if (pageCount <= 0) return Result.Invalid(REASON_OUTSIDE)
        val selected = LinkedHashSet<Int>()
        for (item in items) {
            val pages = when (item) {
                "all" -> (1..pageCount).toList()

                "odd" -> (1..pageCount).filter { it % 2 == 1 }

                "even" -> (1..pageCount).filter { it % 2 == 0 }

                "first" -> listOf(1)

                "last" -> listOf(pageCount)

                else -> when (val parsed = parseItem(item, pageCount)) {
                    is Result.Pages -> parsed.indices.map { it + 1 }
                    is Result.Invalid -> return parsed
                }
            }
            if (pages.any { it < 1 || it > pageCount }) return Result.Invalid(REASON_OUTSIDE)
            selected.addAll(pages.map { it - 1 })
        }
        return Result.Pages(selected.toList())
    }

    /** One number or one range, as zero-based indices. */
    private fun parseItem(item: String, pageCount: Int): Result {
        val bounds = item.split('-').map { it.trim() }
        if (bounds.size > 2) return Result.Invalid(REASON_MALFORMED)
        val first = number(bounds[0], pageCount) ?: return Result.Invalid(REASON_MALFORMED)
        val last = if (bounds.size == 2) number(bounds[1], pageCount) ?: return Result.Invalid(REASON_MALFORMED) else first
        if (first < 1 || last < 1 || first > pageCount || last > pageCount) return Result.Invalid(REASON_OUTSIDE)
        val from = minOf(first, last)
        val to = maxOf(first, last)
        return Result.Pages((from..to).map { it - 1 })
    }

    /** A page number, where `last` stands for the file's last page; null when the text is neither. */
    private fun number(text: String, pageCount: Int): Int? = when (text) {
        "last" -> pageCount
        "first" -> 1
        else -> text.toIntOrNull()
    }

    const val REASON_EMPTY = "pdf_range_empty"
    const val REASON_MALFORMED = "pdf_range_invalid"
    const val REASON_OUTSIDE = "pdf_range_outside"
}

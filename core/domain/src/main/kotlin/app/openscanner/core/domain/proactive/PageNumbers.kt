// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.proactive

/** The page number a page prints: its own number, and the total when it says one (FR-AI-016). */
data class PageNumber(
    val current: Int,
    val total: Int?,
)

/**
 * Reads the page numbers a scanned page prints, and finds the gaps and repeats in a document's set of them (M6 6.3, FR-AI-016).
 *
 * A page is numbered when its text says so: `Page 3 of 5`, `Seite 3 von 5`, `p. 3 / 5`, or a short footer line `3/5`. Only a footer
 * line counts for the bare form, and only one of the last few lines, because a date or an amount in the body is `12/31` too. A
 * number is kept only when it is between one and the total and the total is at most [MAX_PAGES], so a misread digit cannot
 * invent a document of 900 pages.
 *
 * The warnings need at least [MIN_NUMBERED] numbered pages: one number says nothing about the others. With a total, the
 * missing pages are those from one to the total that no page carries. Without one, they are the gaps between the lowest and
 * highest number, so `1, 2, 4` is page 3 missing.
 */
object PageNumbers {
    /** The most pages a document may claim. */
    const val MAX_PAGES: Int = 999

    /** The fewest numbered pages a set must have before its gaps are reported. */
    const val MIN_NUMBERED: Int = 2

    /** How many lines at the bottom of a page are searched for a bare `3/5` footer. */
    private const val FOOTER_LINES = 3

    /** The page number on [text], or null when the page says none. */
    fun readFrom(text: String): PageNumber? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        // A page prints its number at its top or bottom, so the labelled forms are read from those lines only: the same words in the
        // body are a reference to another page, as in "as set out on page 5".
        val edges = lines.filterIndexed { index, _ -> index < FOOTER_LINES || index >= lines.size - FOOTER_LINES }.joinToString("\n")
        // A `Page 7 of 5` is a misread, not a page, and it says nothing: the bare forms below do not rescue it.
        LABELLED_OF.find(edges)?.let { match ->
            val current = match.groupValues[1].toIntOrNull()
            val total = match.groupValues[2].toIntOrNull()
            return if (current != null && total != null && current in 1..total && total <= MAX_PAGES) {
                PageNumber(current, total)
            } else {
                null
            }
        }
        lines.takeLast(FOOTER_LINES).forEach { line ->
            FOOTER.matchEntire(line)?.let { match ->
                val current = match.groupValues[1].toIntOrNull()
                val total = match.groupValues[2].toIntOrNull()
                if (current != null && total != null && current in 1..total && total <= MAX_PAGES) {
                    return PageNumber(current, total)
                }
            }
        }
        LABELLED.find(edges)?.let { match ->
            val current = match.groupValues[1].toIntOrNull()
            if (current != null && current in 1..MAX_PAGES) return PageNumber(current, null)
        }
        return null
    }

    /**
     * What the numbers of a document's pages say, one entry per page in page order (null for a page that prints none).
     * Blank pages are not known here; the caller adds them from the fingerprints.
     */
    fun check(numbers: List<PageNumber?>): PageSetReport {
        val present = numbers.filterNotNull()
        val expected = present.mapNotNull { it.total }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenByDescending { it.key })
            .firstOrNull()
            ?.key
        if (present.size < MIN_NUMBERED) {
            return PageSetReport(
                numbered = present.size,
                expectedTotal = expected,
                missing = emptyList(),
                duplicated = emptyList(),
                blankPages = emptyList(),
            )
        }
        val currents = present.map { it.current }
        val seen = currents.toSet()
        val duplicated = currents.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.sorted()
        val range = if (expected != null) 1..expected else currents.min()..currents.max()
        val missing = range.filter { it !in seen }
        return PageSetReport(
            numbered = present.size,
            expectedTotal = expected,
            missing = missing,
            duplicated = duplicated,
            blankPages = emptyList(),
        )
    }

    private val LABELLED_OF = Regex(
        """(?iu)(?<!\p{L})(?:page|pg\.?|p\.|seite|s\.|pagina|página|pag\.?|strona|side|sida|blz\.?)\s*(\d{1,3})\s*""" +
            """(?:of|von|/|de|sur|di|van|av|z)\s*(\d{1,3})(?!\d)""",
    )

    private val LABELLED = Regex("""(?iu)(?<!\p{L})(?:page|seite|pagina|página|strona|side)\s*(\d{1,3})(?!\d)""")

    private val FOOTER = Regex("""(\d{1,3})\s*/\s*(\d{1,3})""")
}

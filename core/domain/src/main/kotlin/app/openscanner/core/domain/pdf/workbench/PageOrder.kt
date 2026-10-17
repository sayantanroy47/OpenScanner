// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

/**
 * Reorders pages across one or more files (FR-PDF-010): interleave, reverse and sort. Every function is pure and generic, so the
 * same rules order the pages of the grid, the test fixtures and the scanned fronts and backs of a duplex job.
 */
object PageOrder {
    /**
     * Alternates [first] and [second]: first[0], second[0], first[1], second[1] and so on. When the lists differ in length the
     * longer one's remaining pages follow in their order.
     *
     * A duplex scan often feeds the backs in reverse (the last sheet first), so [reverseSecond] turns the second list round before
     * it is interleaved. With fronts 1, 3, 5 and backs 6, 4, 2 scanned in that order, `reverseSecond = true` gives 1 to 6.
     */
    fun <T> interleave(first: List<T>, second: List<T>, reverseSecond: Boolean = false): List<T> {
        val back = if (reverseSecond) second.asReversed() else second
        val rounds = maxOf(first.size, back.size)
        val out = ArrayList<T>(first.size + back.size)
        for (round in 0 until rounds) {
            first.getOrNull(round)?.let(out::add)
            back.getOrNull(round)?.let(out::add)
        }
        return out
    }

    /** The pages in the opposite order. */
    fun <T> reversed(pages: List<T>): List<T> = pages.asReversed().toList()

    /**
     * The pages sorted back to their origin: by the position of their file in [documentRank] (lower first), then by their page
     * number inside the file. The sort is stable, so pages with equal keys keep the order they had.
     */
    fun <T> sortedByOrigin(pages: List<T>, documentRank: (T) -> Int, pageNumber: (T) -> Int): List<T> =
        pages.sortedWith(compareBy<T>({ documentRank(it) }, { pageNumber(it) }))
}

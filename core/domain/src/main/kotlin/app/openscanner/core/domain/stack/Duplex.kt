// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.stack

import app.openscanner.core.domain.filter.AutoEnhance

/**
 * Double-sided scanning with a sheet feeder you do not have (M1 1.16-02, FR-CAP-023).
 *
 * The person scans the fronts of a stack, turns the stack over, and scans the backs. The two passes are two lists, and the
 * document wants them as `front 1, back 1, front 2, back 2, ...`: this is the merge. Turning the whole stack over reverses
 * it - the last sheet's back is on top - so by default the backs are taken in reverse; a person who turns each sheet over
 * on its own has [BackOrder.SAME].
 */
object Duplex {
    enum class BackOrder {
        /** The backs were scanned in the order the fronts were. */
        SAME,

        /** The stack was turned over, so the backs came last sheet first. */
        REVERSED,
    }

    /**
     * A page with at most this many sampled pixels at or near black is a blank back: dust and sensor noise, not print. It is an
     * absolute count rather than a share, because a share of a small picture is so few pixels that a page number, or one short
     * line, reads as nothing at all and the back would be dropped with the person's text on it.
     */
    const val BLANK_INK_PIXELS = 8

    /**
     * [fronts] and [backs] as one list, a front and then its back.
     *
     * The passes need not be the same length: a stack whose last backs were not scanned keeps its remaining fronts at the
     * end in order, and backs with no front are kept after the pairs, so nothing the person scanned is lost.
     */
    fun <T> interleave(fronts: List<T>, backs: List<T>, order: BackOrder = BackOrder.REVERSED): List<T> {
        val inOrder = if (order == BackOrder.REVERSED) backs.asReversed() else backs
        val paired = minOf(fronts.size, inOrder.size)
        return buildList {
            for (i in 0 until paired) {
                add(fronts[i])
                add(inOrder[i])
            }
            addAll(fronts.drop(paired))
            addAll(inOrder.drop(paired))
        }
    }

    /** True when a page's statistics say there is nothing printed on it. An unmeasured page is never called blank. */
    fun isBlank(stats: AutoEnhance.Stats): Boolean = stats.measurable && stats.inkPixels <= BLANK_INK_PIXELS

    /**
     * What the merge produces: the order of every page, and which of the backs were blank and dropped from it.
     * [dropped] is kept so the screen can say how many were removed and undo can put them back where they were.
     */
    data class Plan<T>(val order: List<T>, val dropped: List<Dropped<T>>)

    /** A page removed from the merged order, with the index it had in the order before the removal. */
    data class Dropped<T>(val page: T, val index: Int)

    fun <T> plan(
        fronts: List<T>,
        backs: List<T>,
        order: BackOrder = BackOrder.REVERSED,
        dropBlankBacks: Boolean = true,
        isBlank: (T) -> Boolean,
    ): Plan<T> {
        val merged = interleave(fronts, backs, order)
        if (!dropBlankBacks) return Plan(merged, emptyList())
        val backSet = backs.toHashSet()
        val dropped = ArrayList<Dropped<T>>()
        val kept = ArrayList<T>(merged.size)
        merged.forEachIndexed { index, page ->
            // Only a back can be dropped: a blank front is the person's page, and a deliberately blank sheet.
            if (page in backSet && isBlank(page)) dropped += Dropped(page, index) else kept += page
        }
        return Plan(kept, dropped)
    }

    /** The merged order with the dropped pages put back where they were (undo). */
    fun <T> restore(kept: List<T>, dropped: List<Dropped<T>>): List<T> {
        val result = kept.toMutableList()
        dropped.sortedBy { it.index }.forEach { result.add(it.index.coerceAtMost(result.size), it.page) }
        return result
    }
}

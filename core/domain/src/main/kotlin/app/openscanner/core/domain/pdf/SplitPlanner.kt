// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import app.openscanner.engine.pdf.PdfInfo

/** How a PDF is split (FR-PDF-003). */
sealed interface SplitMode {
    /** Ranges as typed, "1-3, 5, 8-10"; each comma-separated item becomes one part. */
    data class Ranges(val text: String) : SplitMode

    /** Parts of [count] pages; the last part holds what is left. */
    data class EveryPages(val count: Int) : SplitMode

    /** One part per top-level bookmark, from its page to the next bookmark's page. Pages before the first bookmark form a part of their own. */
    data object ByBookmarks : SplitMode

    /** Parts that each come in under [targetBytes], measured from each page's own size. */
    data class ToTargetSize(val targetBytes: Long) : SplitMode
}

/** The parts a split will write, or why it cannot be planned. */
sealed interface SplitPlan {
    /**
     * @property parts the zero-based pages of each part, in order.
     * @property oversizedPages pages that come in over the target on their own; they are parts of one page each, and the caller
     *   tells the user they could not be made smaller by splitting.
     */
    data class Parts(val parts: List<List<Int>>, val oversizedPages: List<Int> = emptyList()) : SplitPlan

    data class Invalid(val reasonKey: String) : SplitPlan
}

/**
 * Plans how a PDF is split. Pure: the only thing it does not know is how big a page is, which it asks for through
 * [pageBytes] when the mode is a target size.
 */
object SplitPlanner {
    /** The share of the target a part may use, the same margin the scan size search keeps (SizeOptimizer). */
    const val SAFETY_MARGIN = 0.96

    /**
     * @param pairBytes the size of a file of two pages measured together, for a size target. It tells the fixed part of a file (the
     *   structure every file has once) apart from each page's own share, so a part is filled to its real size rather than to the sum
     *   of single-page files, which each carry that fixed part. Null means no fixed part is assumed.
     * @param pageBytes the size of a file of one page, for a size target.
     */
    suspend fun plan(
        mode: SplitMode,
        info: PdfInfo,
        pairBytes: (suspend (Int, Int) -> Long)? = null,
        pageBytes: suspend (Int) -> Long,
    ): SplitPlan = when (mode) {
        is SplitMode.Ranges -> when (val selection = PageRanges.parse(mode.text, info.pageCount)) {
            is PageSelection.Parsed -> SplitPlan.Parts(selection.groups)
            is PageSelection.Invalid -> SplitPlan.Invalid(selection.reasonKey)
        }

        is SplitMode.EveryPages -> if (mode.count < 1) {
            SplitPlan.Invalid(REASON_COUNT)
        } else {
            SplitPlan.Parts((0 until info.pageCount).toList().chunked(mode.count))
        }

        SplitMode.ByBookmarks -> byBookmarks(info)

        is SplitMode.ToTargetSize -> if (mode.targetBytes <= 0L) {
            SplitPlan.Invalid(REASON_TARGET)
        } else {
            bySize(info.pageCount, mode.targetBytes, pairBytes, pageBytes)
        }
    }

    private fun byBookmarks(info: PdfInfo): SplitPlan {
        val starts = info.bookmarks
            .filter { it.depth == 0 && it.pageIndex in 0 until info.pageCount }
            .map { it.pageIndex }
            .distinct()
            .sorted()
        if (starts.isEmpty()) return SplitPlan.Invalid(REASON_NO_BOOKMARKS)
        val parts = ArrayList<List<Int>>(starts.size + 1)
        if (starts.first() > 0) parts += (0 until starts.first()).toList()
        for ((position, start) in starts.withIndex()) {
            val end = starts.getOrNull(position + 1) ?: info.pageCount
            parts += (start until end).toList()
        }
        return SplitPlan.Parts(parts)
    }

    /**
     * Fills each part with pages, in order, while its estimated size stays under the budget. The estimate of a part is its fixed part
     * once plus each page's own share, so a page added to a part costs its size less the fixed part.
     */
    private suspend fun bySize(
        pageCount: Int,
        targetBytes: Long,
        pairBytes: (suspend (Int, Int) -> Long)?,
        pageBytes: suspend (Int) -> Long,
    ): SplitPlan {
        val budget = (targetBytes * SAFETY_MARGIN).toLong()
        val sizes = ArrayList<Long>(pageCount)
        for (page in 0 until pageCount) sizes += pageBytes(page)
        val fixed = fixedBytesOf(sizes, pairBytes)
        val parts = ArrayList<List<Int>>()
        val oversized = ArrayList<Int>()
        var current = ArrayList<Int>()
        var used = 0L
        for (page in 0 until pageCount) {
            val size = sizes[page]
            if (size > budget) {
                if (current.isNotEmpty()) {
                    parts += current
                    current = ArrayList()
                }
                parts += listOf(page)
                oversized += page
                continue
            }
            if (current.isEmpty()) {
                current += page
                used = size
                continue
            }
            val grown = used + (size - fixed).coerceAtLeast(0L)
            if (grown > budget) {
                parts += current
                current = arrayListOf(page)
                used = size
            } else {
                current += page
                used = grown
            }
        }
        if (current.isNotEmpty()) parts += current
        return SplitPlan.Parts(parts, oversized)
    }

    /**
     * The fixed part of a file: two single-page files each hold it, and the two-page file holds it once, so the sum of the singles less
     * the pair is the fixed part. It is kept between zero and the smaller single page; without a pair it is zero.
     */
    private suspend fun fixedBytesOf(sizes: List<Long>, pairBytes: (suspend (Int, Int) -> Long)?): Long {
        if (pairBytes == null || sizes.size < 2) return 0L
        val pair = pairBytes(0, 1)
        return (sizes[0] + sizes[1] - pair).coerceIn(0L, minOf(sizes[0], sizes[1]))
    }

    const val REASON_COUNT = "pdf_split_count_invalid"
    const val REASON_TARGET = "pdf_split_target_invalid"
    const val REASON_NO_BOOKMARKS = "pdf_split_no_bookmarks"
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.ReadBox

/** One value of a read that sits on a page: the page it is on, and the box it was read from. */
internal data class ReadMark(val pageIndex: Int, val box: ReadBox)

/**
 * The marks of every value of [read] that has a box on its page, in the order the read lists them: the values first, then the
 * amounts, then the items. A value read without a position (a file's read, or a value typed in) has no mark.
 */
internal fun readMarks(read: FinancialRead): List<ReadMark> = buildList {
    val texts = listOf(
        read.number,
        read.vendor,
        read.buyer,
        read.payeeAccount,
        read.sellerTaxId,
        read.buyerTaxId,
        read.irn,
        read.date,
        read.dueDate,
        read.currency,
    )
    texts.forEach { text -> if (text != null) markOf(text.pageIndex, text.box) }
    listOf(read.subtotal, read.tax, read.total).forEach { amount -> if (amount != null) markOf(amount.pageIndex, amount.box) }
    read.lines.forEach { line -> markOf(line.pageIndex, line.box) }
}

private fun MutableList<ReadMark>.markOf(pageIndex: Int, box: ReadBox?) {
    if (box != null) add(ReadMark(pageIndex, box))
}

/** The boxes to draw over page [pageIndex] of the desk, in the order [readMarks] gives them. */
internal fun readBoxesOn(read: FinancialRead, pageIndex: Int): List<ReadBox> =
    readMarks(read).filter { it.pageIndex == pageIndex }.map { it.box }

/** The first page a read's values are on, so the desk opens on the page the numbers come from; page 0 when none has a place. */
internal fun firstReadPage(read: FinancialRead): Int = readMarks(read).minOfOrNull { it.pageIndex } ?: 0

/** [index] kept inside the pages a document has: 0 when it has none, otherwise the nearest existing page. */
internal fun clampedPage(index: Int, pageCount: Int): Int = if (pageCount <= 0) 0 else index.coerceIn(0, pageCount - 1)

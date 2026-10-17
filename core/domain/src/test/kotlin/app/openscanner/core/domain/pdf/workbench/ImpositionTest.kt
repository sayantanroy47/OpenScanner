// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ImpositionTest {
    /** A sheet's pages as 1-based numbers, with empty places as 0, so a booklet reads like a printer's dummy. */
    private fun Imposition.BookletSide.numbers(): List<Int> = listOf(left, right).map { (it ?: -1) + 1 }

    private fun booklet(pages: Int, signature: Int? = null): List<List<List<Int>>> =
        Imposition.booklet(pages, signature).map { listOf(it.front.numbers(), it.back.numbers()) }

    @Test
    fun `four pages on one sheet are front 4 and 1, back 2 and 3`() {
        assertThat(booklet(4)).containsExactly(listOf(listOf(4, 1), listOf(2, 3))).inOrder()
    }

    @Test
    fun `eight pages in one signature give the printer's order of two sheets`() {
        assertThat(booklet(8)).containsExactly(
            listOf(listOf(8, 1), listOf(2, 7)),
            listOf(listOf(6, 3), listOf(4, 5)),
        ).inOrder()
    }

    @Test
    fun `twelve pages give three sheets in signature order`() {
        assertThat(booklet(12)).containsExactly(
            listOf(listOf(12, 1), listOf(2, 11)),
            listOf(listOf(10, 3), listOf(4, 9)),
            listOf(listOf(8, 5), listOf(6, 7)),
        ).inOrder()
    }

    @Test
    fun `a page count that is not a multiple of four pads the last sheet with empty places`() {
        // Three pages: one sheet, page 1 on the right of the front, page 2 and page 3 on the back.
        assertThat(booklet(3)).containsExactly(listOf(listOf(0, 1), listOf(2, 3))).inOrder()
    }

    @Test
    fun `five pages need two sheets with three empty places`() {
        // Padded to eight: pages 6, 7 and 8 are empty places, so the second sheet's front is 6|3 with 6 empty, and its back is 4|5.
        assertThat(booklet(5)).containsExactly(
            listOf(listOf(0, 1), listOf(2, 0)),
            listOf(listOf(0, 3), listOf(4, 5)),
        ).inOrder()
    }

    @Test
    fun `each signature of a larger booklet is ordered on its own`() {
        // Eight pages in signatures of four: two single sheets, each 4|1 over 2|3 offset by its signature.
        assertThat(booklet(8, signature = 4)).containsExactly(
            listOf(listOf(4, 1), listOf(2, 3)),
            listOf(listOf(8, 5), listOf(6, 7)),
        ).inOrder()
    }

    @Test
    fun `a short last signature is padded to a whole sheet`() {
        // Six pages with signatures of eight: one signature of eight, two of its places empty.
        assertThat(booklet(6, signature = 8)).containsExactly(
            listOf(listOf(0, 1), listOf(2, 0)),
            listOf(listOf(6, 3), listOf(4, 5)),
        ).inOrder()
    }

    @Test
    fun `every page appears exactly once in a booklet of any length`() {
        for (count in 1..40) {
            val sheets = Imposition.booklet(count)
            val printed = sheets.flatMap { listOf(it.front.left, it.front.right, it.back.left, it.back.right) }
                .filterNotNull()
            assertThat(printed.sorted()).containsExactlyElementsIn((0 until count).toList()).inOrder()
            assertThat(sheets.size * Imposition.SHEET_PAGES).isAtLeast(count)
        }
    }

    @Test
    fun `a booklet of no pages has no sheets`() {
        assertThat(Imposition.booklet(0)).isEmpty()
    }

    @Test
    fun `a signature must be a multiple of four pages`() {
        val failed = runCatching { Imposition.booklet(8, pagesPerSignature = 6) }

        assertThat(failed.isFailure).isTrue()
    }

    @Test
    fun `a signature is at least one folded sheet`() {
        assertThat(runCatching { Imposition.booklet(8, pagesPerSignature = 0) }.isFailure).isTrue()
    }

    @Test
    fun `n-up of four on a 2 by 2 sheet fills the sheet in reading order`() {
        assertThat(Imposition.nUp(4, columns = 2, rows = 2)).containsExactly(listOf(0, 1, 2, 3)).inOrder()
    }

    @Test
    fun `n-up pads the last sheet with empty places`() {
        // Five pages two per sheet: three sheets, the last holds page 4 (index 4) and an empty place.
        assertThat(Imposition.nUp(5, columns = 2, rows = 1)).containsExactly(
            listOf(0, 1),
            listOf(2, 3),
            listOf<Int?>(4, null),
        ).inOrder()
    }

    @Test
    fun `n-up of no pages has no sheets`() {
        assertThat(Imposition.nUp(0, columns = 2, rows = 2)).isEmpty()
    }

    @Test
    fun `n-up places fill row by row, not column by column`() {
        assertThat(Imposition.nUp(3, columns = 3, rows = 1)).containsExactly(listOf(0, 1, 2)).inOrder()
        assertThat(Imposition.nUp(6, columns = 1, rows = 3)).containsExactly(listOf(0, 1, 2), listOf(3, 4, 5)).inOrder()
    }

    @Test
    fun `n-up refuses an empty grid`() {
        assertThat(runCatching { Imposition.nUp(4, columns = 0, rows = 2) }.isFailure).isTrue()
    }
}

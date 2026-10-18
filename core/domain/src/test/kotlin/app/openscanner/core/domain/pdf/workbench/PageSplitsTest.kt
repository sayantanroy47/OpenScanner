// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PageSplitsTest {
    private val spread = Box(0f, 0f, 800f, 600f)

    @Test
    fun `a book spread in halves gives the left page then the right page`() {
        val parts = PageSplits.grid(columns = 2, rows = 1)

        assertThat(parts.map { it.column }).containsExactly(0, 1).inOrder()
        assertThat(parts[0].boxIn(spread)).isEqualTo(Box(0f, 0f, 400f, 600f))
        assertThat(parts[1].boxIn(spread)).isEqualTo(Box(400f, 0f, 800f, 600f))
    }

    @Test
    fun `a right to left book gives the right page first`() {
        val parts = PageSplits.grid(columns = 2, rows = 1, rightToLeft = true)

        assertThat(parts[0].boxIn(spread)).isEqualTo(Box(400f, 0f, 800f, 600f))
        assertThat(parts[1].boxIn(spread)).isEqualTo(Box(0f, 0f, 400f, 600f))
    }

    @Test
    fun `a grid is read row by row from the top`() {
        val parts = PageSplits.grid(columns = 2, rows = 2)

        assertThat(parts.map { it.boxIn(spread) }).containsExactly(
            Box(0f, 300f, 400f, 600f), // top left
            Box(400f, 300f, 800f, 600f), // top right
            Box(0f, 0f, 400f, 300f), // bottom left
            Box(400f, 0f, 800f, 300f), // bottom right
        ).inOrder()
    }

    @Test
    fun `the parts of a grid tile the page with no gap and no overlap`() {
        val parts = PageSplits.grid(columns = 3, rows = 2).map { it.boxIn(spread) }

        // The parts are Float boxes on a page of about half a million square points, so the tolerance is relative to that.
        val whole = (spread.width * spread.height).toDouble()
        val area = parts.sumOf { (it.width * it.height).toDouble() }
        assertThat(area).isWithin(whole * 1e-6).of(whole)
        assertThat(parts).hasSize(6)
    }

    @Test
    fun `a grid needs at least one part each way`() {
        val failed = runCatching { PageSplits.grid(columns = 0, rows = 1) }

        assertThat(failed.isFailure).isTrue()
    }

    @Test
    fun `a grid cannot be finer than the largest allowed`() {
        val failed = runCatching { PageSplits.grid(columns = PageSplits.MAX_PARTS + 1, rows = 1) }

        assertThat(failed.isFailure).isTrue()
    }

    @Test
    fun `a separator page divides the document and is dropped`() {
        val pages = listOf("a", "b", "SEP", "c", "d", "SEP", "e")

        val sections = PageSplits.atBreaks(pages, BreakPage.DROP) { it == "SEP" }

        assertThat(sections).containsExactly(listOf("a", "b"), listOf("c", "d"), listOf("e")).inOrder()
    }

    @Test
    fun `a separator page that is kept opens the section after it`() {
        val pages = listOf("a", "SEP", "b", "c", "SEP", "d")

        val sections = PageSplits.atBreaks(pages, BreakPage.KEEP_WITH_NEXT) { it == "SEP" }

        assertThat(sections).containsExactly(listOf("a"), listOf("SEP", "b", "c"), listOf("SEP", "d")).inOrder()
    }

    @Test
    fun `a separator at the start or end leaves no empty section behind when dropped`() {
        val pages = listOf("SEP", "a", "b", "SEP")

        val sections = PageSplits.atBreaks(pages, BreakPage.DROP) { it == "SEP" }

        assertThat(sections).containsExactly(listOf("a", "b")).inOrder()
    }

    @Test
    fun `two separators in a row are one divider when dropped`() {
        val sections = PageSplits.atBreaks(listOf("a", "SEP", "SEP", "b"), BreakPage.DROP) { it == "SEP" }

        assertThat(sections).containsExactly(listOf("a"), listOf("b")).inOrder()
    }

    @Test
    fun `two separators in a row are both kept when the separators travel with their section`() {
        val sections = PageSplits.atBreaks(listOf("a", "SEP", "SEP", "b"), BreakPage.KEEP_WITH_NEXT) { it == "SEP" }

        assertThat(sections).containsExactly(listOf("a"), listOf("SEP", "SEP", "b")).inOrder()
    }

    @Test
    fun `a trailing separator is not lost when it is kept`() {
        val sections = PageSplits.atBreaks(listOf("a", "SEP"), BreakPage.KEEP_WITH_NEXT) { it == "SEP" }

        assertThat(sections).containsExactly(listOf("a"), listOf("SEP")).inOrder()
    }

    @Test
    fun `a document with only separators gives no sections when they are dropped`() {
        assertThat(PageSplits.atBreaks(listOf("SEP", "SEP"), BreakPage.DROP) { it == "SEP" }).isEmpty()
    }

    @Test
    fun `no separator leaves the document as one section`() {
        assertThat(PageSplits.atBreaks(listOf("a", "b"), BreakPage.DROP) { false }).containsExactly(listOf("a", "b"))
    }

    @Test
    fun `an empty document has no sections`() {
        assertThat(PageSplits.atBreaks(emptyList<String>(), BreakPage.DROP) { true }).isEmpty()
    }

    @Test
    fun `blank pages are removed and the rest keep their order`() {
        val kept = PageSplits.withoutBlanks(listOf(1, 0, 2, 0, 3)) { it == 0 }

        assertThat(kept).containsExactly(1, 2, 3).inOrder()
    }
}

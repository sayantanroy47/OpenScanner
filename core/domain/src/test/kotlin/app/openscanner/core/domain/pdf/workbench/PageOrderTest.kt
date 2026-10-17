// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PageOrderTest {
    @Test
    fun `interleave alternates the two lists, first then second`() {
        assertThat(PageOrder.interleave(listOf("a1", "a2", "a3"), listOf("b1", "b2", "b3")))
            .containsExactly("a1", "b1", "a2", "b2", "a3", "b3").inOrder()
    }

    @Test
    fun `a duplex scan with fronts 1 3 5 and backs fed in reverse combines to 1 to 6`() {
        // The scanner feeds the backs last sheet first: 6, 4, 2 for the backs of sheets 1, 2 and 3.
        val fronts = listOf(1, 3, 5)
        val backs = listOf(6, 4, 2)

        val combined = PageOrder.interleave(fronts, backs, reverseSecond = true)

        assertThat(combined).containsExactly(1, 2, 3, 4, 5, 6).inOrder()
    }

    @Test
    fun `without reversing, the same backs come out in the wrong order`() {
        val combined = PageOrder.interleave(listOf(1, 3, 5), listOf(6, 4, 2), reverseSecond = false)

        assertThat(combined).containsExactly(1, 6, 3, 4, 5, 2).inOrder()
    }

    @Test
    fun `a longer front list keeps its remaining pages in order`() {
        assertThat(PageOrder.interleave(listOf(1, 2, 3, 4), listOf(10, 20)))
            .containsExactly(1, 10, 2, 20, 3, 4).inOrder()
    }

    @Test
    fun `a longer back list keeps its remaining pages in order`() {
        assertThat(PageOrder.interleave(listOf(1), listOf(10, 20, 30)))
            .containsExactly(1, 10, 20, 30).inOrder()
    }

    @Test
    fun `interleaving with an empty list returns the other list`() {
        assertThat(PageOrder.interleave(emptyList<Int>(), listOf(1, 2))).containsExactly(1, 2).inOrder()
        assertThat(PageOrder.interleave(listOf(1, 2), emptyList<Int>())).containsExactly(1, 2).inOrder()
        assertThat(PageOrder.interleave(emptyList<Int>(), emptyList<Int>())).isEmpty()
    }

    @Test
    fun `interleave does not change the lists it is given`() {
        val first = mutableListOf(1, 2)
        val second = mutableListOf(3, 4)

        PageOrder.interleave(first, second, reverseSecond = true)

        assertThat(first).containsExactly(1, 2).inOrder()
        assertThat(second).containsExactly(3, 4).inOrder()
    }

    @Test
    fun `reversed returns the pages last to first without changing the input`() {
        val pages = listOf(1, 2, 3)

        assertThat(PageOrder.reversed(pages)).containsExactly(3, 2, 1).inOrder()
        assertThat(pages).containsExactly(1, 2, 3).inOrder()
    }

    @Test
    fun `reversing an empty list gives an empty list`() {
        assertThat(PageOrder.reversed(emptyList<Int>())).isEmpty()
    }

    @Test
    fun `sort by origin puts the file first in its rank and then the page in its file`() {
        // Pages from two files, shuffled: (file, page) pairs, with file A ranked 0 and file B ranked 1.
        val shuffled = listOf("B2", "A3", "B1", "A1", "A2")
        val rank = mapOf("A" to 0, "B" to 1)

        val sorted = PageOrder.sortedByOrigin(
            shuffled,
            documentRank = { rank.getValue(it.take(1)) },
            pageNumber = { it.drop(1).toInt() },
        )

        assertThat(sorted).containsExactly("A1", "A2", "A3", "B1", "B2").inOrder()
    }

    @Test
    fun `sort by origin is stable for pages with the same origin`() {
        val pages = listOf("x" to 1, "y" to 1, "z" to 0)

        val sorted = PageOrder.sortedByOrigin(pages, documentRank = { 0 }, pageNumber = { it.second })

        assertThat(sorted).containsExactly("z" to 0, "x" to 1, "y" to 1).inOrder()
    }

    @Test
    fun `sort by origin of nothing is nothing`() {
        assertThat(PageOrder.sortedByOrigin(emptyList<Int>(), documentRank = { 0 }, pageNumber = { it })).isEmpty()
    }
}

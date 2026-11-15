// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PageRangesTest {
    @Test
    fun `a single page is read one based`() {
        val parsed = PageRanges.parse("3", pageCount = 5) as PageSelection.Parsed

        assertThat(parsed.groups).containsExactly(listOf(2))
    }

    @Test
    fun `each comma separated item becomes its own group, in the order typed`() {
        val parsed = PageRanges.parse("1-3, 5, 8-9", pageCount = 10) as PageSelection.Parsed

        assertThat(parsed.groups).containsExactly(listOf(0, 1, 2), listOf(4), listOf(7, 8)).inOrder()
    }

    @Test
    fun `an en dash or an em dash reads as a hyphen, as a range copied from a document has`() {
        val parsed = PageRanges.parse("1–3, 5—6", pageCount = 6) as PageSelection.Parsed

        assertThat(parsed.groups).containsExactly(listOf(0, 1, 2), listOf(4, 5)).inOrder()
    }

    @Test
    fun `a range that runs backwards is read as the same range the right way round`() {
        val parsed = PageRanges.parse("5-3", pageCount = 5) as PageSelection.Parsed

        assertThat(parsed.groups).containsExactly(listOf(2, 3, 4))
    }

    @Test
    fun `spaces around items and bounds are ignored`() {
        val parsed = PageRanges.parse("  1 - 2 ,  4  ", pageCount = 4) as PageSelection.Parsed

        assertThat(parsed.groups).containsExactly(listOf(0, 1), listOf(3)).inOrder()
    }

    @Test
    fun `an empty selection is refused with its reason`() {
        assertThat(PageRanges.parse("", 4)).isEqualTo(PageSelection.Invalid(PageRanges.REASON_EMPTY))
    }

    @Test
    fun `a selection of only separators is empty too`() {
        assertThat(PageRanges.parse(" , ,", 4)).isEqualTo(PageSelection.Invalid(PageRanges.REASON_EMPTY))
    }

    @Test
    fun `text that is not a number is malformed`() {
        assertThat(PageRanges.parse("a-b", 4)).isEqualTo(PageSelection.Invalid(PageRanges.REASON_MALFORMED))
        assertThat(PageRanges.parse("two", 4)).isEqualTo(PageSelection.Invalid(PageRanges.REASON_MALFORMED))
    }

    @Test
    fun `a range with three bounds is malformed`() {
        assertThat(PageRanges.parse("1-2-3", 4)).isEqualTo(PageSelection.Invalid(PageRanges.REASON_MALFORMED))
    }

    @Test
    fun `page zero is outside the document, one based`() {
        assertThat(PageRanges.parse("0", 4)).isEqualTo(PageSelection.Invalid(PageRanges.REASON_OUTSIDE))
    }

    @Test
    fun `a page past the end is outside the document`() {
        assertThat(PageRanges.parse("5", 4)).isEqualTo(PageSelection.Invalid(PageRanges.REASON_OUTSIDE))
    }

    @Test
    fun `a range whose end is past the last page is refused, not clipped`() {
        assertThat(PageRanges.parse("3-6", 4)).isEqualTo(PageSelection.Invalid(PageRanges.REASON_OUTSIDE))
    }

    @Test
    fun `the last page of the document is allowed`() {
        val parsed = PageRanges.parse("4", pageCount = 4) as PageSelection.Parsed

        assertThat(parsed.groups).containsExactly(listOf(3))
    }

    @Test
    fun `flattened keeps the first occurrence of each page in typed order`() {
        val parsed = PageRanges.parse("3, 1, 3", pageCount = 3) as PageSelection.Parsed

        assertThat(parsed.flattened()).containsExactly(2, 0).inOrder()
    }
}

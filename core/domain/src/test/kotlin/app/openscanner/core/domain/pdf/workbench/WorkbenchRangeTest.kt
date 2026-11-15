// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.pdf.workbench

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class WorkbenchRangeTest {
    private fun pages(text: String, count: Int): List<Int> =
        (WorkbenchRange.parse(text, count) as WorkbenchRange.Result.Pages).indices

    private fun invalid(text: String, count: Int): String =
        (WorkbenchRange.parse(text, count) as WorkbenchRange.Result.Invalid).reasonKey

    @Test
    fun `a single page number is read one based`() {
        assertThat(pages("3", 5)).containsExactly(2)
    }

    @Test
    fun `the example from the spec keeps the order typed`() {
        // 1-3, 7, odd, even, last of a 10-page file: 1,2,3 then 7, then all odd pages not yet named, then the evens, then page 10.
        assertThat(pages("1-3,7,odd,even,last", 10)).containsExactly(0, 1, 2, 6, 4, 8, 3, 5, 7, 9).inOrder()
    }

    @Test
    fun `odd and even are the pages with odd and even numbers`() {
        assertThat(pages("odd", 5)).containsExactly(0, 2, 4).inOrder()
        assertThat(pages("even", 5)).containsExactly(1, 3).inOrder()
    }

    @Test
    fun `all selects every page and first and last select the ends`() {
        assertThat(pages("all", 3)).containsExactly(0, 1, 2).inOrder()
        assertThat(pages("first", 3)).containsExactly(0)
        assertThat(pages("last", 3)).containsExactly(2)
    }

    @Test
    fun `an en dash in a range reads as a hyphen`() {
        assertThat(pages("1–3", 5)).containsExactly(0, 1, 2).inOrder()
    }

    @Test
    fun `a range may end at last`() {
        assertThat(pages("5-last", 7)).containsExactly(4, 5, 6).inOrder()
    }

    @Test
    fun `a range that runs backwards is read the right way round`() {
        assertThat(pages("5-3", 5)).containsExactly(2, 3, 4).inOrder()
    }

    @Test
    fun `a page named twice is kept once, at its first place`() {
        assertThat(pages("2,1-3,2", 4)).containsExactly(1, 0, 2).inOrder()
    }

    @Test
    fun `spaces and letter case are ignored`() {
        assertThat(pages("  ODD , 2 - 3 ", 4)).containsExactly(0, 2, 1).inOrder()
    }

    @Test
    fun `an empty selection is refused`() {
        assertThat(invalid("", 5)).isEqualTo(WorkbenchRange.REASON_EMPTY)
        assertThat(invalid(" , ,", 5)).isEqualTo(WorkbenchRange.REASON_EMPTY)
    }

    @Test
    fun `a page the file does not have is refused rather than trimmed`() {
        assertThat(invalid("1,6", 5)).isEqualTo(WorkbenchRange.REASON_OUTSIDE)
        assertThat(invalid("0", 5)).isEqualTo(WorkbenchRange.REASON_OUTSIDE)
        assertThat(invalid("4-9", 5)).isEqualTo(WorkbenchRange.REASON_OUTSIDE)
    }

    @Test
    fun `text that is not a range is malformed`() {
        assertThat(invalid("two", 5)).isEqualTo(WorkbenchRange.REASON_MALFORMED)
        assertThat(invalid("1-2-3", 5)).isEqualTo(WorkbenchRange.REASON_MALFORMED)
        assertThat(invalid("-", 5)).isEqualTo(WorkbenchRange.REASON_MALFORMED)
        assertThat(invalid("1-x", 5)).isEqualTo(WorkbenchRange.REASON_MALFORMED)
    }

    @Test
    fun `a document with no pages refuses every selection`() {
        assertThat(invalid("1", 0)).isEqualTo(WorkbenchRange.REASON_OUTSIDE)
    }

    @Test
    fun `odd on a one page file names page one only`() {
        assertThat(pages("odd", 1)).containsExactly(0)
        assertThat(pages("even", 1)).isEmpty()
    }
}

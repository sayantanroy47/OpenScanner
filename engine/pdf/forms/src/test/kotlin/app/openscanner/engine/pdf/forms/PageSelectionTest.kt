// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.engine.pdf.forms

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PageSelectionTest {
    @Test
    fun `all is every page of the document in order`() {
        assertThat(PageSelection.all(3)).containsExactly(0, 1, 2).inOrder()
        assertThat(PageSelection.all(0)).isEmpty()
        assertThat(PageSelection.all(-4)).isEmpty()
    }

    @Test
    fun `all and the star mean every page, in any case and with spaces`() {
        assertThat(PageSelection.parse("all", 4)).containsExactly(0, 1, 2, 3).inOrder()
        assertThat(PageSelection.parse("  ALL ", 2)).containsExactly(0, 1).inOrder()
        assertThat(PageSelection.parse("*", 2)).containsExactly(0, 1).inOrder()
    }

    @Test
    fun `single pages and ranges are counted from one and returned from zero, sorted and without repeats`() {
        assertThat(PageSelection.parse("5, 1-3, 2", 8)).containsExactly(0, 1, 2, 4).inOrder()
        assertThat(PageSelection.parse("3", 3)).containsExactly(2)
    }

    @Test
    fun `a range that ends in a dash runs to the last page`() {
        assertThat(PageSelection.parse("6-", 8)).containsExactly(5, 6, 7).inOrder()
    }

    @Test
    fun `an empty selection, a page past the end and a backwards range are refused`() {
        assertThat(PageSelection.parse("", 4)).isNull()
        assertThat(PageSelection.parse("   ", 4)).isNull()
        assertThat(PageSelection.parse("5", 4)).isNull()
        assertThat(PageSelection.parse("0", 4)).isNull()
        assertThat(PageSelection.parse("3-2", 4)).isNull()
        assertThat(PageSelection.parse("1-9", 4)).isNull()
    }

    @Test
    fun `text that is not a page list is refused`() {
        assertThat(PageSelection.parse("one", 4)).isNull()
        assertThat(PageSelection.parse("1,,2", 4)).isNull()
        assertThat(PageSelection.parse("1-x", 4)).isNull()
        assertThat(PageSelection.parse("1,", 4)).isNull()
    }

    @Test
    fun `a document with no pages has no selection at all`() {
        assertThat(PageSelection.parse("all", 0)).isNull()
        assertThat(PageSelection.parse("1", 0)).isNull()
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.convert.impl

import app.openscanner.core.domain.export.PageRange
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The page range the PDF to pictures screen reads from the person's typing. */
class PageRangeParseTest {
    @Test
    fun `empty and all mean every page`() {
        assertThat(parsePageRange("", 10)).isEqualTo(PageRange.All)
        assertThat(parsePageRange("  ", 10)).isEqualTo(PageRange.All)
        assertThat(parsePageRange("all", 10)).isEqualTo(PageRange.All)
        assertThat(parsePageRange("ALL", 10)).isEqualTo(PageRange.All)
    }

    @Test
    fun `a single page number is one page, counted from one`() {
        assertThat(parsePageRange("3", 10)).isEqualTo(PageRange.Single(2))
    }

    @Test
    fun `a range is inclusive and counted from one`() {
        assertThat(parsePageRange("2-5", 10)).isEqualTo(PageRange.Span(2, 5))
        assertThat(parsePageRange("2 - 5", 10)).isEqualTo(PageRange.Span(2, 5))
    }

    @Test
    fun `a range written backwards is still that range`() {
        assertThat(parsePageRange("5-2", 10)).isEqualTo(PageRange.Span(5, 2))
    }

    @Test
    fun `a page the document does not have is not a valid range`() {
        assertThat(parsePageRange("11", 10)).isNull()
        assertThat(parsePageRange("8-11", 10)).isNull()
    }

    @Test
    fun `page zero is not a page`() {
        assertThat(parsePageRange("0", 10)).isNull()
    }

    @Test
    fun `anything that is not a number or a range is not valid`() {
        assertThat(parsePageRange("two", 10)).isNull()
        assertThat(parsePageRange("1,2", 10)).isNull()
        assertThat(parsePageRange("1-", 10)).isNull()
    }

    @Test
    fun `the last page of the document is valid`() {
        assertThat(parsePageRange("10", 10)).isEqualTo(PageRange.Single(9))
    }
}

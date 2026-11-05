// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SnippetTest {
    private val start = '\u0001'
    private val end = '\u0002'

    @Test
    fun `the match marks become a range of the plain text`() {
        val read = markedSnippet("a ${start}total$end for March")

        assertThat(read.text).isEqualTo("a total for March")
        assertThat(read.highlights).containsExactly(2..6)
    }

    @Test
    fun `brackets in the page text are text, not a highlight`() {
        val read = markedSnippet("see [1] and ${start}invoice$end")

        assertThat(read.text).isEqualTo("see [1] and invoice")
        assertThat(read.highlights).containsExactly(12..18)
    }

    @Test
    fun `line breaks are collapsed and the range moves with the text`() {
        val read = markedSnippet("line one\n${start}total$end\n due ")

        assertThat(read.text).isEqualTo("line one total due")
        assertThat(read.highlights).containsExactly(9..13)
    }

    @Test
    fun `a snippet with no marks has no highlight`() {
        val read = markedSnippet("nothing marked here")

        assertThat(read.text).isEqualTo("nothing marked here")
        assertThat(read.highlights).isEmpty()
    }

    @Test
    fun `an excerpt is found by its query ignoring case, after its whitespace is collapsed`() {
        val read = plainSnippet("  Account\n 12345678   balance ", "1234")

        assertThat(read.text).isEqualTo("Account 12345678 balance")
        assertThat(read.highlights).containsExactly(8..11)
    }

    @Test
    fun `an excerpt without the query has no highlight`() {
        val read = plainSnippet("account balance", "1234")

        assertThat(read.text).isEqualTo("account balance")
        assertThat(read.highlights).isEmpty()
    }
}

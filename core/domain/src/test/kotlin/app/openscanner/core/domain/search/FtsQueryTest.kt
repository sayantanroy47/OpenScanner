// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The query builder (FR-SRCH-001).
 *
 * The tests that matter most are the injection ones. An FTS MATCH expression is a small language, and a
 * user's text reaching it unescaped is a syntax error on every keystroke at best and a different query
 * at worst - the kind of bug that quietly returns the wrong results rather than failing loudly.
 */
class FtsQueryTest {
    @Test
    fun `the words the scan is given drop the punctuation at their edges`() {
        // The short-query scan matches its text literally, so a full stop or a comma on the query must not reach it.
        assertThat(FtsQuery.normalised("CV.")).isEqualTo("CV")
        assertThat(FtsQuery.normalised("  Mr,  Smith ")).isEqualTo("Mr Smith")
        assertThat(FtsQuery.normalised("日本")).isEqualTo("日本")
    }

    @Test
    fun `a single word becomes a quoted term`() {
        assertThat(FtsQuery.of("invoice")).isEqualTo("\"invoice\"*")
    }

    @Test
    fun `several words become a conjunction`() {
        // A conjunction rather than a disjunction: a search box that widens as you type is confusing,
        // and a user who wants either word can search twice.
        assertThat(FtsQuery.of("invoice total")).isEqualTo("\"invoice\" \"total\"*")
    }

    @Test
    fun `the last term is prefix-matched so search-as-you-type works`() {
        assertThat(FtsQuery.of("invo")).isEqualTo("\"invo\"*")
        assertThat(FtsQuery.of("total invoi")).isEqualTo("\"total\" \"invoi\"*")
    }

    @Test
    fun `an earlier term is not prefix-matched`() {
        // Otherwise a completed first word would also match every word starting with it, which widens
        // the result set exactly when the user is trying to narrow it.
        assertThat(FtsQuery.of("invoice tot")).isEqualTo("\"invoice\" \"tot\"*")
    }

    @Test
    fun `a numeric term is never prefix-matched`() {
        // Someone typing "1234" wants 1234, not 12345 and 123456.
        assertThat(FtsQuery.of("1234")).isEqualTo("\"1234\"")
        assertThat(FtsQuery.of("invoice 1234")).isEqualTo("\"invoice\" \"1234\"")
    }

    @Test
    fun `a short term is not prefix-matched`() {
        // "a*" matches most of the library, which is slower and less useful than matching nothing.
        assertThat(FtsQuery.of("ab")).isEqualTo("\"ab\"")
        assertThat(FtsQuery.of("abc")).isEqualTo("\"abc\"*")
    }

    @Test
    fun `a double quote in the query cannot break out of its term`() {
        val built = FtsQuery.of("in\"voice")

        // FTS's phrase syntax escapes a literal quote by doubling it, the same convention SQL uses.
        assertThat(built).isEqualTo("\"in\"\"voice\"*")
        assertThat(built!!.count { it == '"' } % 2).isEqualTo(0)
    }

    @Test
    fun `FTS operators in the query are treated as data`() {
        // Every one of these is syntax in a MATCH expression and a word to a user.
        listOf("OR", "NOT", "AND", "NEAR").forEach { operator ->
            val built = FtsQuery.of("invoice $operator total")
            assertThat(built).isEqualTo("\"invoice\" \"$operator\" \"total\"*")
        }
    }

    @Test
    fun `a column filter in the query is treated as data`() {
        // "total:" would be a column filter unescaped, and the user meant the word.
        assertThat(FtsQuery.of("total:")).isEqualTo("\"total\"*")
        assertThat(FtsQuery.of("title:invoice")).isEqualTo("\"title:invoice\"*")
    }

    @Test
    fun `a wildcard in the query is quoted rather than honoured`() {
        assertThat(FtsQuery.of("invo*")).isEqualTo("\"invo*\"*")
        assertThat(FtsQuery.of("*")).isNull()
    }

    @Test
    fun `parentheses and braces are treated as data`() {
        assertThat(FtsQuery.of("(invoice)")).isEqualTo("\"invoice\"*")
        assertThat(FtsQuery.of("{invoice}")).isEqualTo("\"invoice\"*")
    }

    @Test
    fun `an empty or whitespace query has nothing to search for`() {
        assertThat(FtsQuery.of("")).isNull()
        assertThat(FtsQuery.of("   ")).isNull()
        assertThat(FtsQuery.of("\t\n")).isNull()
        assertThat(FtsQuery.isSearchable("")).isFalse()
    }

    @Test
    fun `a query of only punctuation has nothing to search for`() {
        // Quoting it would make FTS look for a phrase that cannot exist.
        assertThat(FtsQuery.of("...")).isNull()
        assertThat(FtsQuery.of("!!! ???")).isNull()
        assertThat(FtsQuery.of("£$€")).isNull()
    }

    @Test
    fun `edge punctuation is dropped but interior punctuation is kept`() {
        assertThat(FtsQuery.of("Total:")).isEqualTo("\"Total\"*")
        assertThat(FtsQuery.of("\"invoice\"")).isEqualTo("\"invoice\"*")
        // "1,234.56" and "e-mail" mean exactly what they look like.
        assertThat(FtsQuery.of("1,234.56")).isEqualTo("\"1,234.56\"")
        assertThat(FtsQuery.of("e-mail")).isEqualTo("\"e-mail\"*")
    }

    @Test
    fun `a currency amount survives as one term`() {
        assertThat(FtsQuery.termsOf("£1,234.56")).containsExactly("1,234.56")
    }

    @Test
    fun `tabs and newlines split terms like spaces`() {
        assertThat(FtsQuery.termsOf("invoice\ttotal\npage")).containsExactly("invoice", "total", "page")
    }

    @Test
    fun `a very long query does not produce an unbounded expression`() {
        val many = (1..500).joinToString(" ") { "word$it" }

        val built = FtsQuery.of(many)

        // Every term is quoted, so the expression cannot become a different query; it is long, which is
        // the user's own input and bounded by the text field.
        assertThat(built).isNotNull()
        assertThat(built!!).startsWith("\"word1\"")
    }

    @Test
    fun `unicode text is quoted rather than escaped away`() {
        // A search that only works in English is not a search.
        assertThat(FtsQuery.of("請求書")).isEqualTo("\"請求書\"*")
        assertThat(FtsQuery.of("café")).isEqualTo("\"café\"*")
    }

    @Test
    fun `a quoted run is one phrase term, matched as those words side by side`() {
        assertThat(FtsQuery.of("\"table tennis\"")).isEqualTo("\"table tennis\"")
        assertThat(FtsQuery.of("IKEA \"table tennis\" receipt")).isEqualTo("\"IKEA\" \"table tennis\" \"receipt\"*")
        assertThat(FtsQuery.termsOf("\"Jo   Li\"")).containsExactly("Jo Li")
    }

    @Test
    fun `a phrase keeps the punctuation inside it and drops the punctuation at its edges`() {
        assertThat(FtsQuery.termsOf("\"total 1,234.56 EUR.\"")).containsExactly("total 1,234.56 EUR")
    }

    @Test
    fun `a phrase is not prefix-matched, so its last word is matched whole`() {
        assertThat(FtsQuery.of("invoice \"total due\"")).isEqualTo("\"invoice\" \"total due\"")
    }

    @Test
    fun `a quote left open searches the rest of the query as one phrase, as it is typed`() {
        assertThat(FtsQuery.of("\"table ten")).isEqualTo("\"table ten\"")
        assertThat(FtsQuery.of("\"table ten  ")).isEqualTo("\"table ten\"")
    }

    @Test
    fun `empty quotes enclose nothing and are dropped`() {
        assertThat(FtsQuery.of("\"\"")).isNull()
        assertThat(FtsQuery.isSearchable("\"\"")).isFalse()
        assertThat(FtsQuery.of("\"\" invoice")).isEqualTo("\"invoice\"*")
        assertThat(FtsQuery.of("\" \" invoice")).isEqualTo("\"invoice\"*")
    }

    @Test
    fun `a quote inside a word is data, not the start of a phrase`() {
        assertThat(FtsQuery.termsOf("in\"voice total")).containsExactly("in\"voice", "total").inOrder()
    }

    @Test
    fun `the substring expression needs three characters per term and has no wildcard`() {
        assertThat(FtsQuery.substringOf("1234")).isEqualTo("\"1234\"")
        assertThat(FtsQuery.substringOf("total 12 invoice")).isEqualTo("\"total\" \"invoice\"")
        assertThat(FtsQuery.substringOf("日本語")).isEqualTo("\"日本語\"")
    }

    @Test
    fun `a query with no term of three characters is short`() {
        assertThat(FtsQuery.isShort("日本")).isTrue()
        assertThat(FtsQuery.isShort("a b")).isTrue()
        assertThat(FtsQuery.isShort("日本語")).isFalse()
        assertThat(FtsQuery.isShort("ab invoice")).isFalse()
        assertThat(FtsQuery.isShort("  ")).isFalse()
        assertThat(FtsQuery.substringOf("ab")).isNull()
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.naming

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class NamingTemplateTest {
    private val october = LocalDate.of(2026, 10, 17)
    private val full = NamingFacts(
        date = october,
        issuer = "Acme Ltd",
        title = "Lease renewal",
        firstLine = "Dear tenant",
        type = null,
    )
    private val gb = Locale.UK
    private val us = Locale.US

    private fun render(template: String, facts: NamingFacts = full, taken: List<String> = emptyList(), locale: Locale = gb) =
        NamingTemplate.render(template, facts, locale, taken)

    // ------------------------------------------------------------------ the default template

    @Test
    fun `the default template names a document from its date and issuer`() {
        assertThat(render(NamingTemplate.DEFAULT)).isEqualTo("2026-10-17 Acme Ltd")
    }

    @Test
    fun `the default falls back to the title when there is no issuer`() {
        assertThat(render(NamingTemplate.DEFAULT, full.copy(issuer = null))).isEqualTo("2026-10-17 Lease renewal")
    }

    @Test
    fun `the default falls back to the first line when there is no issuer or title`() {
        assertThat(render(NamingTemplate.DEFAULT, full.copy(issuer = null, title = null)))
            .isEqualTo("2026-10-17 Dear tenant")
    }

    @Test
    fun `a document with no date is named from its text alone, with no stray separator`() {
        assertThat(render(NamingTemplate.DEFAULT, full.copy(date = null))).isEqualTo("Acme Ltd")
    }

    @Test
    fun `a document with nothing usable has no name`() {
        assertThat(render(NamingTemplate.DEFAULT, NamingFacts())).isNull()
    }

    @Test
    fun `a blank template is the default`() {
        assertThat(render("   ")).isEqualTo("2026-10-17 Acme Ltd")
    }

    // ------------------------------------------------------------------ every token

    @Test
    fun `date takes a java time pattern`() {
        assertThat(render("{date:dd.MM.yyyy}")).isEqualTo("17.10.2026")
        assertThat(render("{date:d MMM yyyy}", locale = gb)).isEqualTo("17 Oct 2026")
        assertThat(render("{date:yyyy}")).isEqualTo("2026")
    }

    @Test
    fun `date with no argument is the ISO-like default`() {
        assertThat(render("{date}")).isEqualTo("2026-10-17")
    }

    @Test
    fun `date styles print the date in the locale's own words`() {
        assertThat(render("{date:long}", locale = us)).isEqualTo("October 17, 2026")
        assertThat(render("{date:full}", locale = us)).contains("2026")
        // The exact styles are the platform's (CLDR), so the test asserts the parts a reader would find, not the separators.
        assertThat(render("{date:short}", locale = gb)).contains("17")
        assertThat(render("{date:short}", locale = gb)).contains("10")
        assertThat(render("{date:medium}", locale = gb)).contains("2026")
    }

    @Test
    fun `date names its months in the locale when the pattern does`() {
        assertThat(render("{date:d MMMM yyyy}", locale = Locale.GERMANY)).isEqualTo("17 Oktober 2026")
        assertThat(render("{date:d MMMM yyyy}", locale = Locale.FRANCE)).isEqualTo("17 octobre 2026")
    }

    @Test
    fun `a date pattern that cannot format a date falls back to the default pattern`() {
        assertThat(render("{date:HH:mm}")).isEqualTo("2026-10-17")
    }

    @Test
    fun `date token name is case insensitive`() {
        assertThat(render("{DATE:yyyy}")).isEqualTo("2026")
    }

    @Test
    fun `issuer title firstline and type resolve from the facts`() {
        assertThat(render("{issuer}")).isEqualTo("Acme Ltd")
        assertThat(render("{title}")).isEqualTo("Lease renewal")
        assertThat(render("{firstline}")).isEqualTo("Dear tenant")
        assertThat(render("{type}")).isNull()
        assertThat(render("{type}", full.copy(type = "Invoice"))).isEqualTo("Invoice")
    }

    @Test
    fun `counter is one when nothing is taken, and padded when given a width`() {
        assertThat(render("{issuer} {counter}")).isEqualTo("Acme Ltd 1")
        assertThat(render("{issuer} {counter:3}")).isEqualTo("Acme Ltd 001")
        // A counter is a value of its own, so a template made of it alone still gives a name.
        assertThat(render("{counter:2}", NamingFacts())).isEqualTo("01")
    }

    @Test
    fun `counter steps past names already taken, without regard to case`() {
        assertThat(render("{issuer} {counter}", taken = listOf("acme ltd 1", "Acme Ltd 2"))).isEqualTo("Acme Ltd 3")
    }

    @Test
    fun `counter with no taken names is the first`() {
        assertThat(render("{date} {issuer} {counter}", taken = listOf("2025-01-01 Other"))).isEqualTo("2026-10-17 Acme Ltd 1")
    }

    @Test
    fun `a template without a counter ignores the taken names`() {
        assertThat(render("{issuer}", taken = listOf("Acme Ltd"))).isEqualTo("Acme Ltd")
    }

    @Test
    fun `a counter that runs out of numbers gives no name`() {
        val taken = (1..NamingTemplate.MAX_COUNTER).map { "Acme Ltd $it" }
        assertThat(render("{issuer} {counter}", taken = taken)).isNull()
    }

    // ------------------------------------------------------------------ fallbacks

    @Test
    fun `a fallback chain uses the first token with a value`() {
        assertThat(render("{type|issuer|title}")).isEqualTo("Acme Ltd")
        assertThat(render("{type|issuer|title}", full.copy(issuer = null))).isEqualTo("Lease renewal")
        assertThat(render("{type|issuer|title|firstline}", full.copy(issuer = null, title = null))).isEqualTo("Dear tenant")
    }

    @Test
    fun `an unknown type never appears in a name, because no classifier has named one`() {
        assertThat(render("{type} {date:yyyy}")).isEqualTo("2026")
    }

    @Test
    fun `a fallback chain can start with a date`() {
        assertThat(render("{date:yyyy|issuer}", full.copy(date = null))).isEqualTo("Acme Ltd")
        assertThat(render("{date:yyyy|issuer}")).isEqualTo("2026")
    }

    @Test
    fun `an unknown token resolves to nothing, and is reported as a problem`() {
        assertThat(render("{foo} {date}")).isEqualTo("2026-10-17")
        assertThat(NamingTemplate.problems("{foo} {date}")).containsExactly(NamingTemplate.Problem.UnknownToken("foo"))
    }

    // ------------------------------------------------------------------ separators and sanitising

    @Test
    fun `separators left by an empty token are tidied`() {
        assertThat(render("{date:yyyy-MM-dd} - {issuer}", full.copy(issuer = null))).isEqualTo("2026-10-17")
        assertThat(render("{issuer} - {title}", full.copy(issuer = null, title = null))).isNull()
        assertThat(render("{date} - {issuer} - {title}", full.copy(issuer = null)))
            .isEqualTo("2026-10-17 - Lease renewal")
    }

    @Test
    fun `doubled separators collapse to one`() {
        assertThat(render("{issuer} -- {title}", full.copy(title = null))).isEqualTo("Acme Ltd")
    }

    @Test
    fun `illegal filename characters are sanitised`() {
        assertThat(render("{issuer}", full.copy(issuer = "Acme/Ltd: <test>?"))).isEqualTo("Acme Ltd test")
        assertThat(render("{issuer}", full.copy(issuer = "a\\b*c|d\"e"))).isEqualTo("a b c d e")
    }

    @Test
    fun `a reserved windows device name is made safe`() {
        assertThat(render("{issuer}", full.copy(issuer = "CON"))).isEqualTo("CON_")
    }

    @Test
    fun `a name is bounded in length`() {
        val long = "x".repeat(300)
        val name = render("{issuer}", full.copy(issuer = long))
        assertThat(name).isNotNull()
        assertThat(name!!.length).isAtMost(120)
    }

    @Test
    fun `whitespace inside a value is collapsed`() {
        assertThat(render("{issuer}", full.copy(issuer = "Acme    \t Ltd"))).isEqualTo("Acme Ltd")
    }

    @Test
    fun `a trailing dot is dropped, which a Windows file name cannot end with`() {
        assertThat(render("{issuer}", full.copy(issuer = "Acme Ltd."))).isEqualTo("Acme Ltd")
    }

    // ------------------------------------------------------------------ problems

    @Test
    fun `the default template and the common forms have no problems`() {
        listOf(
            NamingTemplate.DEFAULT,
            "{date:dd.MM.yyyy} {issuer}",
            "{type|issuer|title|firstline} {counter:3}",
            "Scans {date:long}",
            "plain text with no tokens",
        ).forEach { template -> assertThat(NamingTemplate.problems(template)).isEmpty() }
    }

    @Test
    fun `a blank template is a problem`() {
        assertThat(NamingTemplate.problems("  ")).containsExactly(NamingTemplate.Problem.Empty)
    }

    @Test
    fun `an unclosed or stray brace is a problem`() {
        assertThat(NamingTemplate.problems("{date")).contains(NamingTemplate.Problem.Unbalanced)
        assertThat(NamingTemplate.problems("date}")).contains(NamingTemplate.Problem.Unbalanced)
        assertThat(NamingTemplate.problems("{{date}}")).contains(NamingTemplate.Problem.Unbalanced)
    }

    @Test
    fun `an empty token is an unknown token`() {
        assertThat(NamingTemplate.problems("{}")).containsExactly(NamingTemplate.Problem.UnknownToken(""))
    }

    @Test
    fun `a date pattern that cannot be used is a problem`() {
        assertThat(NamingTemplate.problems("{date:HH:mm}")).containsExactly(NamingTemplate.Problem.BadDatePattern("HH:mm"))
        assertThat(NamingTemplate.problems("{date:yyyy-MM-dd}")).isEmpty()
    }

    @Test
    fun `a counter width that is not a number is a problem`() {
        assertThat(NamingTemplate.problems("{counter:many}")).containsExactly(NamingTemplate.Problem.BadCounterWidth("many"))
    }

    @Test
    fun `the token names the engine knows are the ones the editor offers`() {
        assertThat(NamingTemplate.TOKENS).containsExactly("date", "issuer", "title", "firstline", "type", "counter")
    }

    // ------------------------------------------------------------------ a usable first line (R.5 fix)

    @Test
    fun `a one-letter OCR fragment is not a first line to name a document with`() {
        // The scan's title used to become "I": the first fallback now stops at the date title.
        val fragment = full.copy(issuer = null, title = null, firstLine = "I")
        assertThat(render(NamingTemplate.DEFAULT, fragment)).isEqualTo("2026-10-17")
        assertThat(render("{firstline}", fragment)).isNull()
    }

    @Test
    fun `a first line needs three letters in a run to be a name`() {
        assertThat(NamingTemplate.isUsableFirstLine("I")).isFalse()
        assertThat(NamingTemplate.isUsableFirstLine("ab")).isFalse()
        assertThat(NamingTemplate.isUsableFirstLine("A B C D")).isFalse()
        assertThat(NamingTemplate.isUsableFirstLine("| 4411 |")).isFalse()
        assertThat(NamingTemplate.isUsableFirstLine("  ")).isFalse()
        assertThat(NamingTemplate.isUsableFirstLine(null)).isFalse()
    }

    @Test
    fun `a first line with a word of three letters or more is a name`() {
        assertThat(NamingTemplate.isUsableFirstLine("Tax")).isTrue()
        assertThat(NamingTemplate.isUsableFirstLine("Ab Cdef")).isTrue()
        assertThat(NamingTemplate.isUsableFirstLine("Invoice 4411")).isTrue()
        assertThat(render("{firstline}", full.copy(firstLine = "Invoice 4411"))).isEqualTo("Invoice 4411")
    }

    @Test
    fun `an issuer of two letters still names a document`() {
        assertThat(render(NamingTemplate.DEFAULT, full.copy(issuer = "BP", title = null, firstLine = "I")))
            .isEqualTo("2026-10-17 BP")
    }

    // ------------------------------------------------------------------ locale

    @Test
    fun `the same template gives a different name in a different locale`() {
        val template = "{date:d MMMM yyyy}"
        assertThat(render(template, locale = Locale.GERMANY)).isEqualTo("17 Oktober 2026")
        assertThat(render(template, locale = us)).isEqualTo("17 October 2026")
    }
}

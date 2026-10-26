// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.fields

import app.openscanner.core.domain.extract.ExtractionPage
import app.openscanner.core.domain.extract.plainPage
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate

class CustomFieldRulesTest {
    private fun norm(kind: FieldKind, raw: String, choices: List<String> = emptyList()) = CustomFieldRules.normalise(kind, raw, choices)

    @Test
    fun `a blank value is refused for every kind`() {
        FieldKind.entries.forEach { assertThat(norm(it, "   ")).isNull() }
    }

    @Test
    fun `text is trimmed and capped at its maximum length`() {
        assertThat(norm(FieldKind.TEXT, "  Lease for the flat  ")).isEqualTo("Lease for the flat")
        assertThat(norm(FieldKind.TEXT, "x".repeat(500))).hasLength(CustomFieldRules.MAX_TEXT)
    }

    @Test
    fun `dates are read in ISO, day-month-year with dots or slashes, and stored as ISO`() {
        assertThat(norm(FieldKind.DATE, "2026-03-14")).isEqualTo("2026-03-14")
        assertThat(norm(FieldKind.DATE, "14.03.2026")).isEqualTo("2026-03-14")
        assertThat(norm(FieldKind.DATE, "14/03/2026")).isEqualTo("2026-03-14")
        assertThat(norm(FieldKind.DATE, "14-03-2026")).isEqualTo("2026-03-14")
    }

    @Test
    fun `an impossible calendar date is refused`() {
        assertThat(norm(FieldKind.DATE, "31.02.2026")).isNull()
        assertThat(norm(FieldKind.DATE, "2026-13-01")).isNull()
        assertThat(norm(FieldKind.DATE, "next Tuesday")).isNull()
    }

    @Test
    fun `day-first is the reading for the dotted and slashed forms`() {
        assertThat(CustomFieldRules.date("05.06.2026")).isEqualTo(LocalDate.of(2026, 6, 5))
    }

    @Test
    fun `numbers use a point for decimals and a comma is read as one`() {
        assertThat(norm(FieldKind.NUMBER, "12,5")).isEqualTo("12.5")
        assertThat(norm(FieldKind.NUMBER, "-3")).isEqualTo("-3")
        assertThat(norm(FieldKind.NUMBER, "1 250")).isEqualTo("1250")
    }

    @Test
    fun `a comma followed by three digits is a thousands separator and a space between two digits is not a join`() {
        assertThat(norm(FieldKind.NUMBER, "1,000")).isEqualTo("1000")
        assertThat(norm(FieldKind.NUMBER, "12 50")).isNull()
        assertThat(norm(FieldKind.MONEY, "12 50")).isNull()
        assertThat(norm(FieldKind.MONEY, "1 250.50")).isEqualTo("1250.50")
    }

    @Test
    fun `a number with a letter in it is refused`() {
        assertThat(norm(FieldKind.NUMBER, "12a")).isNull()
        assertThat(norm(FieldKind.NUMBER, "1.2.3")).isNull()
    }

    @Test
    fun `money is written with two decimals and its currency code`() {
        assertThat(norm(FieldKind.MONEY, "€1.234,50")).isEqualTo("1234.50 EUR")
        assertThat(norm(FieldKind.MONEY, "1,234.56")).isEqualTo("1234.56")
        assertThat(norm(FieldKind.MONEY, "12.5 USD")).isEqualTo("12.50 USD")
        assertThat(norm(FieldKind.MONEY, "£7")).isEqualTo("7.00 GBP")
    }

    @Test
    fun `a thousands separator alone is not read as a decimal point`() {
        assertThat(norm(FieldKind.MONEY, "1.234")).isEqualTo("1234.00")
    }

    @Test
    fun `money that is not an amount is refused`() {
        assertThat(norm(FieldKind.MONEY, "about a hundred")).isNull()
        assertThat(norm(FieldKind.MONEY, "12..50")).isNull()
    }

    @Test
    fun `a choice is accepted only when it is one of the options, and comes back as the option written`() {
        val options = listOf("Yes", "No")
        assertThat(norm(FieldKind.CHOICE, "no", options)).isEqualTo("No")
        assertThat(norm(FieldKind.CHOICE, "maybe", options)).isNull()
    }

    @Test
    fun `a label on a page gives the text after it, the policy number for example`() {
        val pages = listOf(ExtractionPage("p1", 0, plainPage("Policy no. 4411-22 Expires 2027")))
        val found = LabelledValues.find("Policy no", pages)
        assertThat(found?.raw).isEqualTo("4411-22 Expires 2027")
        assertThat(found?.pageId).isEqualTo("p1")
    }

    @Test
    fun `a label is matched whole, so a longer word that starts with it does not count`() {
        val pages = listOf(ExtractionPage("p1", 0, plainPage("Policyholder Anna Smith")))
        assertThat(LabelledValues.find("Policy", pages)).isNull()
    }

    @Test
    fun `a label with no value after it finds nothing`() {
        val pages = listOf(ExtractionPage("p1", 0, plainPage("Policy no.")))
        assertThat(LabelledValues.find("Policy no", pages)).isNull()
    }

    @Test
    fun `the label is looked for on the first page first`() {
        val pages = listOf(
            ExtractionPage("p2", 1, plainPage("Policy no. 2222")),
            ExtractionPage("p1", 0, plainPage("Policy no. 1111")),
        )
        assertThat(LabelledValues.find("Policy no", pages)?.raw).isEqualTo("1111")
    }
}

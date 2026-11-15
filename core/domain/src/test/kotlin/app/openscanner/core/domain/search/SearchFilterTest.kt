// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.model.DocumentType
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate

class SearchFilterTest {
    private val receipt = SearchSubject(
        documentId = "d1",
        title = "IKEA",
        docType = DocumentType.RECEIPT,
        pinned = false,
        scannedOn = LocalDate.of(2025, 6, 2),
        amounts = listOf(42.0, 512.5),
    )

    @Test
    fun `a scanned-between filter includes both of its ends`() {
        val inside = SearchFilter.ScannedBetween(LocalDate.of(2025, 6, 2), LocalDate.of(2025, 6, 2), "x")
        val before = SearchFilter.ScannedBetween(LocalDate.of(2025, 6, 3), null, "x")
        val after = SearchFilter.ScannedBetween(null, LocalDate.of(2025, 6, 1), "x")

        assertThat(inside.matches(receipt)).isTrue()
        assertThat(before.matches(receipt)).isFalse()
        assertThat(after.matches(receipt)).isFalse()
    }

    @Test
    fun `an open scanned-between filter accepts every date`() {
        assertThat(SearchFilter.ScannedBetween(null, null, "x").matches(receipt)).isTrue()
    }

    @Test
    fun `a kind filter needs the same kind`() {
        assertThat(SearchFilter.OfType(DocumentType.RECEIPT, "x").matches(receipt)).isTrue()
        assertThat(SearchFilter.OfType(DocumentType.PASSPORT, "x").matches(receipt)).isFalse()
    }

    @Test
    fun `an amount filter needs one amount in the text within its bounds`() {
        assertThat(SearchFilter.AmountBetween(500.0, null, "x").matches(receipt)).isTrue()
        assertThat(SearchFilter.AmountBetween(null, 42.0, "x").matches(receipt)).isTrue()
        assertThat(SearchFilter.AmountBetween(600.0, null, "x").matches(receipt)).isFalse()
        assertThat(SearchFilter.AmountBetween(43.0, 500.0, "x").matches(receipt)).isFalse()
    }

    @Test
    fun `an amount filter fails for a document whose text was never read`() {
        val unread = receipt.copy(amounts = emptyList())

        assertThat(SearchFilter.AmountBetween(1.0, null, "x").matches(unread)).isFalse()
    }

    @Test
    fun `a pinned filter needs a pinned document`() {
        assertThat(SearchFilter.Pinned("pinned").matches(receipt)).isFalse()
        assertThat(SearchFilter.Pinned("pinned").matches(receipt.copy(pinned = true))).isTrue()
    }

    @Test
    fun `a query accepts a document only when every filter holds, and an empty query accepts everything`() {
        val parsed = QueryParser.parse("receipts over 500 in 2025", LocalDate.of(2026, 10, 17))

        assertThat(parsed.accepts(receipt)).isTrue()
        assertThat(parsed.accepts(receipt.copy(docType = DocumentType.PASSPORT))).isFalse()
        assertThat(parsed.accepts(receipt.copy(scannedOn = LocalDate.of(2024, 6, 2)))).isFalse()
        assertThat(QueryParser.parse("", LocalDate.of(2026, 10, 17)).accepts(receipt)).isTrue()
    }

    @Test
    fun `amounts are read from currency signs, separators and decimals, not from bare integers`() {
        val text = "Total \$1,234.56 paid, tax 12.5, 2025 and 3,000 items and £7 change"

        assertThat(MoneyText.amountsIn(text)).containsExactly(1234.56, 12.5, 3000.0, 7.0).inOrder()
    }

    @Test
    fun `a number grouped by spaces is an amount beside a currency sign, code or total word`() {
        // French and Czech receipts: "1 200,50 €" is 1200.50, not the 200,50 the decimal form alone would read.
        assertThat(MoneyText.amountsIn("Payé 1 200,50 €")).containsExactly(1200.5)
        assertThat(MoneyText.amountsIn("€ 1 200,50")).containsExactly(1200.5)
        assertThat(MoneyText.amountsIn("EUR 1 200")).containsExactly(1200.0)
        assertThat(MoneyText.amountsIn("1 200 EUR")).containsExactly(1200.0)
        assertThat(MoneyText.amountsIn("\$1 200.50")).containsExactly(1200.5)
        assertThat(MoneyText.amountsIn("Total 1 200,50")).containsExactly(1200.5)
    }

    @Test
    fun `phone numbers, codes and counts made of digit groups are not amounts`() {
        // No currency sign or code beside them and no total word before them, so they are not money.
        assertThat(MoneyText.amountsIn("Call 555 123 456 today")).isEmpty()
        assertThat(MoneyText.amountsIn("Phone +44 20 7946 0958")).isEmpty()
        assertThat(MoneyText.amountsIn("Reference 123 456 789")).isEmpty()
        assertThat(MoneyText.amountsIn("Items 1 200 pages")).isEmpty()
        // A grouping that is not exactly three digits is not a thousands mark.
        assertThat(MoneyText.amountsIn("Paid 12 34 € and 1 2345 €")).containsExactly(34.0, 2345.0).inOrder()
    }

    @Test
    fun `a word starts at the start of the text or after a character that is not a letter or digit`() {
        assertThat(WordText.startsAWord("rental agreement", "rent")).isTrue()
        assertThat(WordText.startsAWord("the rent, paid", "rent")).isTrue()
        assertThat(WordText.startsAWord("current account", "rent")).isFalse()
        assertThat(WordText.startsAWord("parent letter", "rent")).isFalse()
        // A word found inside another is not found, but a later whole occurrence still is.
        assertThat(WordText.startsAWord("current rent", "rent")).isTrue()
        assertThat(WordText.startsAWord("ikeas", "ikea")).isTrue()
        assertThat(WordText.startsAWord("", "rent")).isFalse()
    }

    @Test
    fun `a whole number written before its currency sign is an amount`() {
        // The European order: "500 €" and "Paid 1200€" are money; a bare "1200" with no sign is still not.
        assertThat(MoneyText.amountsIn("Paid 500 € today")).containsExactly(500.0)
        assertThat(MoneyText.amountsIn("Paid 1200€")).containsExactly(1200.0)
        assertThat(MoneyText.amountsIn("Invoice 2025 and 1200 items")).isEmpty()
    }

    @Test
    fun `a bare integer with no separator is not an amount`() {
        assertThat(MoneyText.amountsIn("page 12 of 2025")).isEmpty()
    }

    @Test
    fun `a date or version written with dots is not an amount`() {
        assertThat(MoneyText.amountsIn("Issued 24.10.2025, version 1.2.3, paid 12.50")).containsExactly(12.5)
    }

    @Test
    fun `a full stop that ends the sentence is not part of a currency amount`() {
        assertThat(MoneyText.amountsIn("Paid \$1,234.56.")).containsExactly(1234.56)
    }

    @Test
    fun `a money value is parsed in both the English and the European notation`() {
        assertThat(MoneyText.parse("1,234.56")).isEqualTo(1234.56)
        assertThat(MoneyText.parse("1.234,56")).isEqualTo(1234.56)
        assertThat(MoneyText.parse("1,234")).isEqualTo(1234.0)
        assertThat(MoneyText.parse("500.")).isEqualTo(500.0)
        assertThat(MoneyText.parse("12.5")).isEqualTo(12.5)
        assertThat(MoneyText.parse("\$500")).isEqualTo(500.0)
    }

    @Test
    fun `text with no digits has no money value`() {
        assertThat(MoneyText.parse("abc")).isNull()
        assertThat(MoneyText.parse("")).isNull()
    }

    @Test
    fun `a whole number straight after a total word is the amount`() {
        assertThat(MoneyText.amountsIn("TOTAL 500")).containsExactly(500.0)
        assertThat(MoneyText.amountsIn("Amount: 1200")).containsExactly(1200.0)
        assertThat(MoneyText.amountsIn("Total TTC 75")).containsExactly(75.0)
        assertThat(MoneyText.amountsIn("Gesamt=20")).containsExactly(20.0)
    }

    @Test
    fun `a year, a date, a count or an invoice number is not the amount of a total word`() {
        assertThat(MoneyText.amountsIn("Total 2025")).isEmpty()
        assertThat(MoneyText.amountsIn("Total 24.10.2025")).isEmpty()
        assertThat(MoneyText.amountsIn("Total 2025-01-05")).isEmpty()
        assertThat(MoneyText.amountsIn("Total 3 pages")).isEmpty()
        assertThat(MoneyText.amountsIn("Invoice number 500")).isEmpty()
        assertThat(MoneyText.amountsIn("Invoice 500 total")).isEmpty()
    }

    @Test
    fun `an excluded word leaves out a document that holds it and keeps one that does not`() {
        val exclude = SearchFilter.Exclude("IKEA", "without IKEA")

        assertThat(exclude.matches(receipt.copy(foundWords = setOf("ikea")))).isFalse()
        assertThat(exclude.matches(receipt.copy(foundWords = emptySet()))).isTrue()
    }

    @Test
    fun `an excluded word is found without capitals or accents, as the search folds the text`() {
        assertThat(WordText.fold("Café IKEA")).isEqualTo("cafe ikea")

        val exclude = SearchFilter.Exclude("Café", "without Café")
        assertThat(exclude.matches(receipt.copy(foundWords = setOf(WordText.fold("Café"))))).isFalse()
    }

    @Test
    fun `a document whose text was never read is left out by an exclusion, as an amount filter leaves it out`() {
        assertThat(SearchFilter.Exclude("IKEA", "without IKEA").matches(receipt.copy(foundWords = null))).isFalse()
    }
}

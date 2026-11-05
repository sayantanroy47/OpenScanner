// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.search

import app.openscanner.core.model.DocumentType
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate

/** Plain-words questions into filters and words. Every date is measured from [TODAY], a Saturday in October. */
class QueryParserTest {
    private fun parse(query: String, today: LocalDate = TODAY) = QueryParser.parse(query, today)

    @Test
    fun `a question with a type, an amount, a year and a name reads each part`() {
        val parsed = parse("invoices over 500 from IKEA in 2025")

        assertThat(parsed.filters).containsExactly(
            SearchFilter.OfType(DocumentType.RECEIPT, "invoices"),
            SearchFilter.AmountBetween(500.0, null, "over 500"),
            SearchFilter.ScannedBetween(LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31), "in 2025"),
        ).inOrder()
        assertThat(parsed.text).isEqualTo("IKEA")
        assertThat(parsed.hasFilters).isTrue()
    }

    @Test
    fun `a question with no filter is left as words for the index`() {
        // "invoice" is a document-type filter by design (see "invoices over 500" above), so the words here name no filter at all.
        val parsed = parse("lease total 1234")

        assertThat(parsed.hasFilters).isFalse()
        assertThat(parsed.text).isEqualTo("lease total 1234")
    }

    @Test
    fun `a bare year is a number to search for, not a date`() {
        val parsed = parse("2025")

        assertThat(parsed.filters).isEmpty()
        assertThat(parsed.text).isEqualTo("2025")
    }

    @Test
    fun `a bare month word is not a month, because may is also a verb`() {
        val parsed = parse("what may be missing")

        assertThat(parsed.filters).isEmpty()
        assertThat(parsed.text).isEqualTo("may missing")
    }

    @Test
    fun `last March is the most recent March before this month`() {
        assertThat(parse("last March").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31), "last March"),
        )
    }

    @Test
    fun `last December in October is last year's December`() {
        assertThat(parse("last December").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2025, 12, 1), LocalDate.of(2025, 12, 31), "last December"),
        )
    }

    @Test
    fun `in March is the most recent March that has happened, this month included`() {
        assertThat(parse("in March").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31), "in March"),
        )
        assertThat(parse("in October").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), "in October"),
        )
    }

    @Test
    fun `in December in October is last year, because December has not come yet`() {
        assertThat(parse("in December").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2025, 12, 1), LocalDate.of(2025, 12, 31), "in December"),
        )
    }

    @Test
    fun `this March means the current year's March, whatever the month`() {
        assertThat(parse("this March").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31), "this March"),
        )
    }

    @Test
    fun `a month with a year needs no word in front of it`() {
        assertThat(parse("March 2025").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2025, 3, 1), LocalDate.of(2025, 3, 31), "March 2025"),
        )
        assertThat(parse("sept 2024").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2024, 9, 1), LocalDate.of(2024, 9, 30), "sept 2024"),
        )
    }

    @Test
    fun `last 7 days includes today`() {
        assertThat(parse("last 7 days").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2026, 10, 11), TODAY, "last 7 days"),
        )
    }

    @Test
    fun `last 2 weeks and last 3 months and past 1 year count back from today`() {
        assertThat(parse("last 2 weeks").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2026, 10, 4), TODAY, "last 2 weeks"),
        )
        assertThat(parse("last 3 months").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2026, 7, 18), TODAY, "last 3 months"),
        )
        assertThat(parse("past 1 year").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2025, 10, 18), TODAY, "past 1 year"),
        )
    }

    @Test
    fun `this week runs from Monday to Sunday and last week is the one before`() {
        assertThat(parse("this week").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2026, 10, 12), LocalDate.of(2026, 10, 18), "this week"),
        )
        assertThat(parse("last week").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 11), "last week"),
        )
    }

    @Test
    fun `this month and last month`() {
        assertThat(parse("this month").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), "this month"),
        )
        assertThat(parse("last month").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30), "last month"),
        )
    }

    @Test
    fun `this year and last year`() {
        assertThat(parse("last year").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31), "last year"),
        )
        assertThat(parse("this year").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), "this year"),
        )
    }

    @Test
    fun `today and yesterday are one day each`() {
        assertThat(parse("today").filters).containsExactly(
            SearchFilter.ScannedBetween(TODAY, TODAY, "today"),
        )
        assertThat(parse("yesterday").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2026, 10, 16), LocalDate.of(2026, 10, 16), "yesterday"),
        )
    }

    @Test
    fun `since, before and after a year leave the other side open`() {
        assertThat(parse("since 2024").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2024, 1, 1), null, "since 2024"),
        )
        assertThat(parse("before 2023").filters).containsExactly(
            SearchFilter.ScannedBetween(null, LocalDate.of(2022, 12, 31), "before 2023"),
        )
        assertThat(parse("after 2024").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2025, 1, 1), null, "after 2024"),
        )
    }

    @Test
    fun `over, above, more than and at least are minimums`() {
        assertThat(parse("receipts over 500").filters).contains(SearchFilter.AmountBetween(500.0, null, "over 500"))
        assertThat(parse("above 75").filters).containsExactly(SearchFilter.AmountBetween(75.0, null, "above 75"))
        assertThat(parse("more than 300").filters).containsExactly(
            SearchFilter.AmountBetween(300.0, null, "more than 300"),
        )
        assertThat(parse("at least 40").filters).containsExactly(
            SearchFilter.AmountBetween(40.0, null, "at least 40"),
        )
    }

    @Test
    fun `under, below, less than and at most are maximums`() {
        assertThat(parse("under 50").filters).containsExactly(SearchFilter.AmountBetween(null, 50.0, "under 50"))
        assertThat(parse("below 20").filters).containsExactly(SearchFilter.AmountBetween(null, 20.0, "below 20"))
        assertThat(parse("less than 9").filters).containsExactly(SearchFilter.AmountBetween(null, 9.0, "less than 9"))
        assertThat(parse("at most 12").filters).containsExactly(SearchFilter.AmountBetween(null, 12.0, "at most 12"))
    }

    @Test
    fun `between two amounts gives both bounds, whichever order they are typed in`() {
        assertThat(parse("between 100 and 500").filters).containsExactly(
            SearchFilter.AmountBetween(100.0, 500.0, "between 100 and 500"),
        )
        assertThat(parse("between 500 and 100").filters).containsExactly(
            SearchFilter.AmountBetween(100.0, 500.0, "between 500 and 100"),
        )
    }

    @Test
    fun `an amount keeps its currency sign out of the number and its separators in it`() {
        assertThat(parse("over \$1,200.50").filters).containsExactly(
            SearchFilter.AmountBetween(1200.5, null, "over \$1,200.50"),
        )
        assertThat(parse("under £30").filters).containsExactly(SearchFilter.AmountBetween(null, 30.0, "under £30"))
    }

    @Test
    fun `over followed by a word is not an amount, and stays as a word`() {
        val parsed = parse("invoices over budget")

        assertThat(parsed.filters).containsExactly(SearchFilter.OfType(DocumentType.RECEIPT, "invoices"))
        assertThat(parsed.text).isEqualTo("budget")
    }

    @Test
    fun `document kinds are read from their everyday names, singular or plural`() {
        assertThat(parse("receipts").filters).containsExactly(SearchFilter.OfType(DocumentType.RECEIPT, "receipts"))
        assertThat(parse("passport").filters).containsExactly(SearchFilter.OfType(DocumentType.PASSPORT, "passport"))
        assertThat(parse("photos").filters).containsExactly(SearchFilter.OfType(DocumentType.PHOTO, "photos"))
        assertThat(parse("spreadsheets").filters).containsExactly(SearchFilter.OfType(DocumentType.TABLE, "spreadsheets"))
        assertThat(parse("books").filters).containsExactly(SearchFilter.OfType(DocumentType.BOOK, "books"))
    }

    @Test
    fun `two-word kinds are read as one filter`() {
        assertThat(parse("business cards").filters).containsExactly(
            SearchFilter.OfType(DocumentType.BUSINESS_CARD, "business cards"),
        )
        assertThat(parse("id card").filters).containsExactly(SearchFilter.OfType(DocumentType.ID_CARD, "id card"))
        assertThat(parse("qr codes").filters).containsExactly(SearchFilter.OfType(DocumentType.BARCODE, "qr codes"))
    }

    @Test
    fun `a type word that heads a phrase of its own is words, not a filter`() {
        // "table of contents" in a document that is not a table must still be found by its words.
        val contents = parse("table of contents")
        assertThat(contents.filters).isEmpty()
        assertThat(contents.text).isEqualTo("table contents")

        assertThat(parse("book a meeting").filters).isEmpty()
    }

    @Test
    fun `a type word followed by a filter, a name or nothing is still the type`() {
        assertThat(parse("receipts from IKEA").filters)
            .containsExactly(SearchFilter.OfType(DocumentType.RECEIPT, "receipts"))
        assertThat(parse("table of 2025").filters).containsExactly(
            SearchFilter.OfType(DocumentType.TABLE, "table"),
            SearchFilter.ScannedBetween(LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31), "of 2025"),
        ).inOrder()
        assertThat(parse("receipts please").filters)
            .containsExactly(SearchFilter.OfType(DocumentType.RECEIPT, "receipts"))
    }

    @Test
    fun `pinned and favourites are one filter`() {
        val parsed = parse("pinned invoices")

        assertThat(parsed.filters).containsExactly(
            SearchFilter.Pinned("pinned"),
            SearchFilter.OfType(DocumentType.RECEIPT, "invoices"),
        ).inOrder()
        assertThat(parse("favourites").filters).containsExactly(SearchFilter.Pinned("favourites"))
    }

    @Test
    fun `filler words are dropped from the text, and the words that matter are kept in order`() {
        val parsed = parse("show me the bill for the plumber in 2024")

        assertThat(parsed.filters).containsExactly(
            SearchFilter.OfType(DocumentType.RECEIPT, "bill"),
            SearchFilter.ScannedBetween(LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31), "in 2024"),
        ).inOrder()
        assertThat(parsed.text).isEqualTo("plumber")
    }

    @Test
    fun `the raw query is kept as typed, trimmed`() {
        assertThat(parse("   invoices over 500  ").raw).isEqualTo("invoices over 500")
    }

    @Test
    fun `blank input gives no filters and no text`() {
        val parsed = parse("   ")

        assertThat(parsed.filters).isEmpty()
        assertThat(parsed.text).isEmpty()
        assertThat(parsed.needsAmounts).isFalse()
    }

    @Test
    fun `needsAmounts is true only when an amount filter is present`() {
        assertThat(parse("invoices over 500").needsAmounts).isTrue()
        assertThat(parse("invoices in 2025").needsAmounts).isFalse()
    }

    @Test
    fun `a year is not read from a number that follows a word other than in, of, since, before, after or from`() {
        val parsed = parse("reference 2019")

        assertThat(parsed.filters).isEmpty()
        assertThat(parsed.text).isEqualTo("reference 2019")
    }

    @Test
    fun `a relative span with no unit is not a span`() {
        val parsed = parse("last 7")

        assertThat(parsed.filters).isEmpty()
        assertThat(parsed.text).isEqualTo("7")
    }

    @Test
    fun `a relative span longer than the bound is not read`() {
        assertThat(parse("last 9999 days").filters).isEmpty()
    }

    @Test
    fun `a count after a bound word is a count, not an amount of money`() {
        assertThat(parse("scans over 2 pages").filters).isEmpty()
        assertThat(parse("under 10 years").filters).isEmpty()
        assertThat(parse("between 2 and 5 pages").filters).isEmpty()
        assertThat(parse("over 500 euros").filters).containsExactly(SearchFilter.AmountBetween(500.0, null, "over 500"))
    }

    @Test
    fun `between two years is a range of scanned dates, not of amounts`() {
        assertThat(parse("scans between 2020 and 2025").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2020, 1, 1), LocalDate.of(2025, 12, 31), "between 2020 and 2025"),
        )
        assertThat(parse("between 2025 and 2020").filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2020, 1, 1), LocalDate.of(2025, 12, 31), "between 2025 and 2020"),
        )
    }

    @Test
    fun `a quoted phrase is searched as words, even when it reads like a filter`() {
        val parsed = parse("\"last March\" invoices")

        assertThat(parsed.filters.map { it.source }).containsExactly("invoices")
        assertThat(parsed.text).isEqualTo("\"last March\"")
    }

    @Test
    fun `a quoted phrase that runs over several words is literal to its closing quote`() {
        val parsed = parse("\"over 500\" in 2025")

        assertThat(parsed.filters.map { it.source }).containsExactly("in 2025")
        assertThat(parsed.text).isEqualTo("\"over 500\"")
    }

    @Test
    fun `without, not and a minus sign leave a word out of the documents`() {
        val without = parse("invoices without IKEA")

        assertThat(without.filters).containsExactly(
            SearchFilter.OfType(DocumentType.RECEIPT, "invoices"),
            SearchFilter.Exclude("IKEA", "without IKEA"),
        ).inOrder()
        assertThat(without.text).isEmpty()
        assertThat(parse("receipts not IKEA").filters).containsExactly(
            SearchFilter.OfType(DocumentType.RECEIPT, "receipts"),
            SearchFilter.Exclude("IKEA", "not IKEA"),
        ).inOrder()
        assertThat(parse("lease -deposit").filters).containsExactly(SearchFilter.Exclude("deposit", "-deposit"))
        assertThat(parse("lease -deposit").text).isEqualTo("lease")
    }

    @Test
    fun `a word that starts a filter is not left out, so the filter keeps its meaning`() {
        // "not in 2025": "in" is a filler word, so the year is still the date filter and "not" stays a word.
        val year = parse("not in 2025")
        assertThat(year.filters).containsExactly(
            SearchFilter.ScannedBetween(LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31), "in 2025"),
        )
        assertThat(year.text).isEqualTo("not")

        assertThat(parse("not pinned").filters).containsExactly(SearchFilter.Pinned("pinned"))
        assertThat(parse("without passport").filters).containsExactly(SearchFilter.OfType(DocumentType.PASSPORT, "passport"))
    }

    @Test
    fun `a quoted word is always left out as words, and a hyphen inside a word is not an exclusion`() {
        assertThat(parse("without \"pinned\"").filters)
            .containsExactly(SearchFilter.Exclude("pinned", "without \"pinned\""))
        assertThat(parse("IKEA-shop").filters).isEmpty()
        assertThat(parse("IKEA-shop").text).isEqualTo("IKEA-shop")
    }

    @Test
    fun `needsText is true for an amount or a left-out word, and needsAmounts only for an amount`() {
        assertThat(parse("without IKEA").needsText).isTrue()
        assertThat(parse("without IKEA").needsAmounts).isFalse()
        assertThat(parse("over 500").needsText).isTrue()
        assertThat(parse("over 500").needsAmounts).isTrue()
        assertThat(parse("in 2025").needsText).isFalse()
    }

    companion object {
        val TODAY: LocalDate = LocalDate.of(2026, 10, 17)
    }
}

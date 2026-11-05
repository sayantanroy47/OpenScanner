// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.extract

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class DateParserTest {
    private val today = LocalDate.of(2026, 10, 17)
    private val gb = Locale.forLanguageTag("en-GB")
    private val us = Locale.forLanguageTag("en-US")
    private val de = Locale.forLanguageTag("de-DE")
    private val fr = Locale.forLanguageTag("fr-FR")
    private val ja = Locale.forLanguageTag("ja-JP")

    private fun only(text: String, locale: Locale = gb): LocalDate? =
        DateParser.find(text, locale, today).singleOrNull()?.date

    // ------------------------------------------------------------------ numeric dates

    @Test
    fun `day first numeric dates are read in a day-first locale`() {
        assertThat(only("25/12/2026")).isEqualTo(LocalDate.of(2026, 12, 25))
        assertThat(only("25.12.2026", de)).isEqualTo(LocalDate.of(2026, 12, 25))
        assertThat(only("25-12-2026", fr)).isEqualTo(LocalDate.of(2026, 12, 25))
    }

    @Test
    fun `a part over twelve settles the order whatever the locale`() {
        assertThat(only("25/12/2026", us)).isEqualTo(LocalDate.of(2026, 12, 25))
        assertThat(only("12/25/2026", gb)).isEqualTo(LocalDate.of(2026, 12, 25))
        assertThat(DateParser.find("12/25/2026", gb, today).single().ambiguous).isFalse()
    }

    @Test
    fun `an ambiguous numeric date follows the locale and is marked ambiguous`() {
        val british = DateParser.find("03/04/2026", gb, today).single()
        assertThat(british.date).isEqualTo(LocalDate.of(2026, 4, 3))
        assertThat(british.ambiguous).isTrue()
        val american = DateParser.find("03/04/2026", us, today).single()
        assertThat(american.date).isEqualTo(LocalDate.of(2026, 3, 4))
        assertThat(american.ambiguous).isTrue()
    }

    @Test
    fun `a date whose two first parts are equal is not ambiguous`() {
        assertThat(DateParser.find("05/05/2026", gb, today).single().ambiguous).isFalse()
    }

    @Test
    fun `year first dates are read as written in every locale`() {
        assertThat(only("2026-10-17")).isEqualTo(today)
        assertThat(only("2026/10/17", us)).isEqualTo(today)
        assertThat(only("2026.10.17", de)).isEqualTo(today)
        assertThat(only("2026-10-17", ja)).isEqualTo(today)
    }

    @Test
    fun `japanese and korean locales read a numeric date year first`() {
        assertThat(DateParser.orderFor(ja)).isEqualTo(DateParser.Order.YEAR_FIRST)
        assertThat(only("03/04/2026", ja)).isNotNull()
    }

    @Test
    fun `a two digit year is read in the hundred years before the last year a date may have`() {
        assertThat(only("17/10/26")).isEqualTo(today)
        // A birth year on an ID card: 99 is 1999, not a date 73 years ahead.
        assertThat(only("17.10.99")).isEqualTo(LocalDate.of(1999, 10, 17))
    }

    @Test
    fun `dates with a dash between and a space inside are not read as numbers`() {
        assertThat(only("Serial 4411-0098")).isNull()
        assertThat(only("1.284,50 EUR", de)).isNull()
    }

    // ------------------------------------------------------------------ written dates

    @Test
    fun `written dates are read in english`() {
        assertThat(only("17 Oct 2026")).isEqualTo(today)
        assertThat(only("17th October 2026")).isEqualTo(today)
        assertThat(only("Oct 17, 2026", us)).isEqualTo(today)
        assertThat(only("October 17th, 2026", us)).isEqualTo(today)
        assertThat(only("Sept 3 2026", us)).isEqualTo(LocalDate.of(2026, 9, 3))
        assertThat(only("3 Sept. 2026")).isEqualTo(LocalDate.of(2026, 9, 3))
    }

    @Test
    fun `written dates are read in german`() {
        assertThat(only("17. Oktober 2026", de)).isEqualTo(today)
        assertThat(only("17. Okt. 2026", de)).isEqualTo(today)
        assertThat(only("3. März 2026", de)).isEqualTo(LocalDate.of(2026, 3, 3))
        assertThat(only("3. Mai 2026", de)).isEqualTo(LocalDate.of(2026, 5, 3))
    }

    @Test
    fun `written dates are read in french`() {
        assertThat(only("17 octobre 2026", fr)).isEqualTo(today)
        assertThat(only("5 mars 2026", fr)).isEqualTo(LocalDate.of(2026, 3, 5))
        assertThat(only("1er août 2026", fr)).isNull()
        assertThat(only("12 août 2026", fr)).isEqualTo(LocalDate.of(2026, 8, 12))
        assertThat(only("12 févr. 2026", fr)).isEqualTo(LocalDate.of(2026, 2, 12))
    }

    @Test
    fun `written dates are read in spanish, italian, dutch and portuguese`() {
        assertThat(only("17 de octubre de 2026", Locale.forLanguageTag("es-ES"))).isEqualTo(today)
        assertThat(only("9 novembre 2026", Locale.forLanguageTag("it-IT"))).isEqualTo(LocalDate.of(2026, 11, 9))
        assertThat(only("3 januari 2026", Locale.forLanguageTag("nl-NL"))).isEqualTo(LocalDate.of(2026, 1, 3))
        assertThat(only("17 de outubro de 2026", Locale.forLanguageTag("pt-PT"))).isEqualTo(today)
    }

    @Test
    fun `a written month is read whatever the locale, because the month says it`() {
        assertThat(only("17 octobre 2026", us)).isEqualTo(today)
        assertThat(only("17 Oktober 2026", gb)).isEqualTo(today)
    }

    @Test
    fun `a written date is never ambiguous`() {
        assertThat(DateParser.find("3 May 2026", gb, today).single().ambiguous).isFalse()
    }

    // ------------------------------------------------------------------ impossible and out of range

    @Test
    fun `a date that does not exist is rejected, not corrected`() {
        assertThat(DateParser.find("31/02/2026", gb, today)).isEmpty()
        assertThat(DateParser.find("30 February 2026", gb, today)).isEmpty()
        assertThat(DateParser.find("29/02/2025", gb, today)).isEmpty()
        assertThat(DateParser.find("00/10/2026", gb, today)).isEmpty()
        assertThat(DateParser.find("13/13/2026", gb, today)).isEmpty()
    }

    @Test
    fun `a leap day in a leap year is a date`() {
        assertThat(only("29/02/2028")).isEqualTo(LocalDate.of(2028, 2, 29))
    }

    @Test
    fun `a year before 1900 or more than ten years ahead is rejected`() {
        assertThat(only("01/01/1850")).isNull()
        assertThat(only("01/01/2037")).isNull()
        assertThat(only("01/01/2036")).isEqualTo(LocalDate.of(2036, 1, 1))
        assertThat(only("01/01/1900")).isEqualTo(LocalDate.of(1900, 1, 1))
    }

    @Test
    fun `a two-digit year is read in the century that keeps it within reach`() {
        // With today in 2026 the latest year a date may have is 2036: 36 is 2036, and 37 to 99 are birth years of the last century.
        assertThat(only("01/01/36")).isEqualTo(LocalDate.of(2036, 1, 1))
        assertThat(only("01/01/37")).isEqualTo(LocalDate.of(1937, 1, 1))
        assertThat(only("01/01/99")).isEqualTo(LocalDate.of(1999, 1, 1))
    }

    @Test
    fun `text that only looks like a date is not one`() {
        assertThat(DateParser.find("Version 2.4.1", gb, today)).isEmpty()
        assertThat(DateParser.find("Tel 0123 456 789", gb, today)).isEmpty()
        assertThat(DateParser.find("12-34-5678", gb, today)).isEmpty()
        assertThat(DateParser.find("Invoice 7781", gb, today)).isEmpty()
    }

    // ------------------------------------------------------------------ positions and sets

    @Test
    fun `find gives the position and the literal text of each date`() {
        val found = DateParser.find("Due 17/10/2026.", gb, today).single()
        assertThat(found.start).isEqualTo(4)
        assertThat(found.end).isEqualTo(14)
        assertThat(found.literal).isEqualTo("17/10/2026")
    }

    @Test
    fun `several dates are found in the order they appear`() {
        val found = DateParser.find("from 01/09/2026 to 30/09/2026 and 17 Oct 2026", gb, today)
        assertThat(found.map { it.date }).containsExactly(
            LocalDate.of(2026, 9, 1),
            LocalDate.of(2026, 9, 30),
            today,
        ).inOrder()
    }

    @Test
    fun `a text with no date gives none`() {
        assertThat(DateParser.find("Thank you for your custom", gb, today)).isEmpty()
    }

    @Test
    fun `parseWhole reads a text that is one date and nothing else`() {
        assertThat(DateParser.parseWhole("17 Oct 2026", gb, today)).isEqualTo(today)
        assertThat(DateParser.parseWhole("  17/10/2026  ", gb, today)).isEqualTo(today)
        assertThat(DateParser.parseWhole("Due 17 Oct 2026", gb, today)).isNull()
        assertThat(DateParser.parseWhole("31/02/2026", gb, today)).isNull()
    }

    @Test
    fun `the locale's order is the one a numeric date is read with`() {
        assertThat(DateParser.orderFor(gb)).isEqualTo(DateParser.Order.DAY_FIRST)
        assertThat(DateParser.orderFor(de)).isEqualTo(DateParser.Order.DAY_FIRST)
        assertThat(DateParser.orderFor(us)).isEqualTo(DateParser.Order.MONTH_FIRST)
        assertThat(DateParser.orderFor(Locale.forLanguageTag("en-PH"))).isEqualTo(DateParser.Order.MONTH_FIRST)
    }

    @Test
    fun `written dates in capitals with accents are read`() {
        assertThat(only("17 FÉVRIER 2026", fr)).isEqualTo(LocalDate.of(2026, 2, 17))
        assertThat(only("17. MÄRZ 2026", de)).isEqualTo(LocalDate.of(2026, 3, 17))
        assertThat(only("FÉVRIER 17, 2026", fr)).isEqualTo(LocalDate.of(2026, 2, 17))
    }

    @Test
    fun `a written date may have dashes between its parts`() {
        assertThat(only("Paid 17-Oct-2026")).isEqualTo(LocalDate.of(2026, 10, 17))
        assertThat(only("Paid 17-Oct-26")).isEqualTo(LocalDate.of(2026, 10, 17))
    }
}

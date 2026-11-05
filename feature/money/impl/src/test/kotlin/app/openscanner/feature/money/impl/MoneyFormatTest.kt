// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

/** M2 6.2-03 and 6.2-04: how money is read off the form and shown on the screen, and the periods the ledger offers. */
class MoneyFormatTest {
    private val today = LocalDate.of(2026, 10, 17)

    @Test
    fun an_amount_typed_in_either_convention_is_read_in_minor_units() {
        assertThat(MoneyFormat.parse("12,50", "EUR")).isEqualTo(1250L)
        assertThat(MoneyFormat.parse("1.234,56", "EUR")).isEqualTo(123456L)
        assertThat(MoneyFormat.parse("1,234.56", "USD")).isEqualTo(123456L)
    }

    @Test
    fun an_amount_with_decimals_in_a_currency_with_none_is_refused() {
        assertThat(MoneyFormat.parse("12.50", "JPY")).isNull()
    }

    @Test
    fun a_date_is_read_only_as_a_real_iso_date() {
        assertThat(MoneyFormat.parseDate("2026-10-03")).isEqualTo(LocalDate.of(2026, 10, 3))
        assertThat(MoneyFormat.parseDate("2026-02-30")).isNull()
        assertThat(MoneyFormat.parseDate("03/10/2026")).isNull()
    }

    @Test
    fun a_currency_is_three_letters_in_capitals_once_typed() {
        assertThat(MoneyFormat.parseCurrency(" eur ")).isEqualTo("EUR")
        assertThat(MoneyFormat.parseCurrency("eu")).isNull()
        assertThat(MoneyFormat.parseCurrency("EURO")).isNull()
    }

    @Test
    fun the_field_shows_the_amount_with_the_digits_its_currency_has() {
        assertThat(MoneyFormat.editable(1250, "EUR", Locale.US)).isEqualTo("12.50")
        assertThat(MoneyFormat.editable(1250, "JPY", Locale.US)).isEqualTo("1250")
    }

    @Test
    fun the_field_shows_the_locale_decimal_mark_and_reads_it_back() {
        assertThat(MoneyFormat.editable(1250, "EUR", Locale.GERMANY)).isEqualTo("12,50")
        assertThat(MoneyFormat.parse(MoneyFormat.editable(1250, "EUR", Locale.GERMANY), "EUR")).isEqualTo(1250L)
    }

    @Test
    fun a_typed_date_is_read_in_the_locale_order_and_shown_back_in_it() {
        assertThat(MoneyFormat.parseDate("05.03.2026", Locale.GERMANY)).isEqualTo(LocalDate.of(2026, 3, 5))
        assertThat(MoneyFormat.parseDate("03/04/2026", Locale.US)).isEqualTo(LocalDate.of(2026, 3, 4))
        assertThat(MoneyFormat.parseDate("03/04/2026", Locale.UK)).isEqualTo(LocalDate.of(2026, 4, 3))
        assertThat(MoneyFormat.parseDate("2026-10-03", Locale.GERMANY)).isEqualTo(LocalDate.of(2026, 10, 3))
        assertThat(MoneyFormat.parseDate("31.02.2026", Locale.GERMANY)).isNull()
        val shown = MoneyFormat.dateText(LocalDate.of(2026, 3, 5), Locale.GERMANY)
        assertThat(MoneyFormat.parseDate(shown, Locale.GERMANY)).isEqualTo(LocalDate.of(2026, 3, 5))
    }

    @Test
    fun the_screen_shows_money_in_the_locale_with_the_currency_symbol() {
        val shown = MoneyFormat.display(1250, "EUR", Locale.forLanguageTag("en-GB"))

        assertThat(shown).contains("12.50")
        assertThat(shown).contains("€")
    }

    @Test
    fun an_unknown_currency_code_is_shown_as_its_code_and_the_amount() {
        val shown = MoneyFormat.display(1250, "XYZ", Locale.forLanguageTag("en-GB"))

        assertThat(shown).contains("12.50")
    }

    @Test
    fun the_periods_cover_this_month_the_last_three_months_and_this_year() {
        assertThat(MoneyPeriod.THIS_MONTH.range(today).from).isEqualTo(LocalDate.of(2026, 10, 1))
        assertThat(MoneyPeriod.THIS_MONTH.range(today).to).isEqualTo(LocalDate.of(2026, 10, 31))
        assertThat(MoneyPeriod.LAST_THREE_MONTHS.range(today).from).isEqualTo(LocalDate.of(2026, 8, 1))
        assertThat(MoneyPeriod.LAST_THREE_MONTHS.range(today).to).isEqualTo(LocalDate.of(2026, 10, 31))
        assertThat(MoneyPeriod.THIS_YEAR.range(today).from).isEqualTo(LocalDate.of(2026, 1, 1))
        assertThat(MoneyPeriod.THIS_YEAR.range(today).to).isEqualTo(LocalDate.of(2026, 12, 31))
    }

    @Test
    fun a_locale_currency_is_its_region_currency_and_a_region_less_locale_is_assumed_dollars() {
        assertThat(localeCurrency(Locale.forLanguageTag("en-US"))).isEqualTo("USD")
        assertThat(localeCurrency(Locale.GERMANY)).isEqualTo("EUR")
        assertThat(localeCurrency(Locale.UK)).isEqualTo("GBP")
        assertThat(localeCurrency(Locale.forLanguageTag("und"))).isEqualTo(FALLBACK_CURRENCY)
        assertThat(localeCurrency(Locale.forLanguageTag("en"))).isEqualTo(FALLBACK_CURRENCY)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** M2 6.2-01, FR-AI-008: money amounts as receipts print them, in both separator conventions, and the currencies they name. */
class MoneyParserTest {
    private fun only(text: String, digits: Int = 2): Long? = MoneyParser.find(text, digits).singleOrNull()?.minor

    @Test
    fun a_point_decimal_and_a_comma_decimal_give_the_same_minor_units() {
        assertThat(only("12.50")).isEqualTo(1250L)
        assertThat(only("12,50")).isEqualTo(1250L)
    }

    @Test
    fun a_thousands_separator_is_read_in_either_convention() {
        assertThat(only("1,234.56")).isEqualTo(123456L)
        assertThat(only("1.234,56")).isEqualTo(123456L)
        assertThat(only("1 234,56")).isEqualTo(123456L)
        assertThat(only("1'234.50")).isEqualTo(123450L)
    }

    @Test
    fun a_separator_followed_by_three_digits_is_a_thousands_separator() {
        assertThat(only("1,234")).isEqualTo(123400L)
        assertThat(only("12.345")).isEqualTo(1234500L)
    }

    @Test
    fun a_single_digit_decimal_is_padded_to_the_currency_digits() {
        assertThat(only("12,5")).isEqualTo(1250L)
    }

    @Test
    fun a_negative_amount_is_negative() {
        assertThat(only("-3,00")).isEqualTo(-300L)
        assertThat(only("−3,00")).isEqualTo(-300L)
    }

    @Test
    fun a_currency_with_no_decimals_reads_a_whole_number_in_its_units() {
        assertThat(only("1250", digits = 0)).isEqualTo(1250L)
        assertThat(only("1.250", digits = 0)).isEqualTo(1250L)
    }

    @Test
    fun a_currency_with_three_decimals_keeps_them() {
        assertThat(only("1.234,567", digits = 3)).isEqualTo(1234567L)
        assertThat(only("1.2345", digits = 3)).isNull()
    }

    @Test
    fun more_decimals_than_the_currency_has_is_not_an_amount_of_it() {
        assertThat(only("12,5055")).isNull()
    }

    @Test
    fun a_date_is_not_an_amount() {
        assertThat(MoneyParser.find("Date 12.10.2026", 2)).isEmpty()
        assertThat(MoneyParser.find("12/10/2026", 2)).isEmpty()
    }

    @Test
    fun a_percentage_is_not_an_amount() {
        assertThat(MoneyParser.find("VAT 20%", 2)).isEmpty()
        assertThat(MoneyParser.find("VAT 20% 0,97", 2).map { it.minor }).containsExactly(97L)
    }

    @Test
    fun a_code_or_a_word_with_digits_is_not_an_amount() {
        assertThat(MoneyParser.find("Invoice #7781", 2)).isEmpty()
        assertThat(MoneyParser.find("A1.50", 2)).isEmpty()
    }

    @Test
    fun every_amount_in_a_line_is_found_with_where_it_is() {
        val found = MoneyParser.find("2 x 3,50 = 7,00 EUR", 2)

        assertThat(found.map { it.minor }).containsExactly(200L, 350L, 700L).inOrder()
        assertThat(found.last().literal).isEqualTo("7,00")
        assertThat(found.last().hasDecimals).isTrue()
    }

    @Test
    fun an_integer_is_marked_as_having_no_decimals() {
        assertThat(MoneyParser.find("Total 3", 2).single().hasDecimals).isFalse()
    }

    @Test
    fun a_whole_text_is_read_as_one_amount_with_a_currency_mark_around_it() {
        assertThat(MoneyParser.parseWhole("€ 12,50", 2)).isEqualTo(1250L)
        assertThat(MoneyParser.parseWhole("12,50 EUR", 2)).isEqualTo(1250L)
        assertThat(MoneyParser.parseWhole("12,50 and more", 2)).isNull()
    }

    @Test
    fun a_three_letter_word_that_is_not_a_currency_code_is_not_stripped_from_a_whole_text() {
        assertThat(MoneyParser.parseWhole("Tax 12,50", 2)).isNull()
        assertThat(MoneyParser.parseWhole("fee 5,00", 2)).isNull()
        assertThat(MoneyParser.parseWhole("GBP 12,50", 2)).isEqualTo(1250L)
    }

    @Test
    fun currencies_are_detected_by_code_and_by_unambiguous_symbol() {
        assertThat(Currencies.detect("TOTAL EUR 12.00")?.code).isEqualTo("EUR")
        assertThat(Currencies.detect("Summe 4,17 €")?.code).isEqualTo("EUR")
        assertThat(Currencies.detect("TOTAL £5.82")?.code).isEqualTo("GBP")
        assertThat(Currencies.detect("Total ₹ 120")?.code).isEqualTo("INR")
    }

    @Test
    fun a_dollar_sign_names_the_dollar_only_with_less_confidence() {
        val found = Currencies.detect("Total $17.92")

        assertThat(found?.code).isEqualTo("USD")
        assertThat(found?.confidence).isEqualTo(Currencies.UNSURE)
    }

    @Test
    fun a_code_inside_a_word_is_not_a_currency() {
        assertThat(Currencies.detect("STORE TOTAL 12.00")).isNull()
        assertThat(Currencies.detect("Total 12.00")).isNull()
    }

    @Test
    fun the_minor_digits_of_known_currencies_are_right() {
        assertThat(Currencies.minorDigits("EUR")).isEqualTo(2)
        assertThat(Currencies.minorDigits("JPY")).isEqualTo(0)
        assertThat(Currencies.minorDigits("KWD")).isEqualTo(3)
        assertThat(Currencies.minorDigits("IQD")).isEqualTo(3)
        assertThat(Currencies.minorDigits("XYZ")).isEqualTo(2)
        assertThat(Currencies.isKnown("xyz")).isFalse()
    }

    @Test
    fun a_currency_code_or_a_colon_written_straight_before_the_amount_is_read() {
        assertThat(only("EUR12,50")).isEqualTo(1250L)
        assertThat(only("CHF12.50")).isEqualTo(1250L)
        assertThat(only("Total:12.50")).isEqualTo(1250L)
    }

    @Test
    fun an_amount_written_straight_after_rs_or_fr_with_its_point_is_read() {
        assertThat(only("Rs.250.00")).isEqualTo(25000L)
        assertThat(only("RS.250")).isEqualTo(25000L)
        assertThat(only("Fr.12.50")).isEqualTo(1250L)
        assertThat(MoneyParser.find("Fr.12.10.2026", 2)).isEmpty()
    }

    @Test
    fun the_indian_grouping_in_lakhs_and_crores_is_one_amount() {
        assertThat(only("1,08,892.00")).isEqualTo(10889200L)
        assertThat(only("₹ 12,34,56,789")).isEqualTo(12345678900L)
        assertThat(only("1,234.56")).isEqualTo(123456L)
    }

    @Test
    fun a_currency_with_three_decimals_reads_one_mark_before_three_digits_as_its_decimal_point() {
        assertThat(only("12.500", digits = 3)).isEqualTo(12500L)
        assertThat(only("0,750", digits = 3)).isEqualTo(750L)
        assertThat(MoneyParser.find("12.500", 3).single().hasDecimals).isTrue()
        assertThat(only("12.500", digits = 2)).isEqualTo(1250000L)
    }

    @Test
    fun a_colon_after_a_digit_or_a_word_that_is_not_a_code_is_still_not_an_amount() {
        assertThat(MoneyParser.find("Time 10:30", 2)).isEmpty()
        assertThat(MoneyParser.find("Notes12.50", 2)).isEmpty()
    }
}

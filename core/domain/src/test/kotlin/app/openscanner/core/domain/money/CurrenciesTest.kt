// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** M2 6.2-01, FR-AI-008: the currency a receipt line names, and the symbols that name more than one currency. */
class CurrenciesTest {
    @Test
    fun a_currency_code_or_an_unambiguous_symbol_is_confident() {
        assertThat(Currencies.detect("Total CHF 32.70")?.code).isEqualTo("CHF")
        assertThat(Currencies.detect("Summe 4,17 €")?.code).isEqualTo("EUR")
    }

    @Test
    fun fr_before_a_date_is_not_a_currency_because_it_is_the_abbreviation_of_friday() {
        assertThat(Currencies.detect("Fr. 12.10.2026 14:32")).isNull()
    }

    @Test
    fun rs_before_an_amount_is_read_as_rupees_but_only_as_a_hint() {
        val detected = Currencies.detect("Total Rs 250")

        assertThat(detected?.code).isEqualTo("INR")
        assertThat(detected?.confidence).isEqualTo(Currencies.UNSURE)
        assertThat(detected?.literal).isEqualTo("Rs")
        assertThat(Currencies.detect("TOTAL RS.250")?.code).isEqualTo("INR")
    }

    @Test
    fun rs_inside_a_word_or_with_no_amount_after_it_is_not_a_currency() {
        assertThat(Currencies.detect("Opening HRS 9 to 5")).isNull()
        assertThat(Currencies.detect("Mrs Smith")).isNull()
    }

    @Test
    fun fr_before_an_amount_is_read_as_francs_but_only_as_a_hint() {
        val detected = Currencies.detect("Fr. 12,50")

        assertThat(detected?.code).isEqualTo("CHF")
        assertThat(detected?.confidence).isEqualTo(Currencies.UNSURE)
    }

    @Test
    fun a_zero_decimal_iso_currency_is_known_and_has_no_minor_digits() {
        assertThat(Currencies.isKnown("XAF")).isTrue()
        assertThat(Currencies.minorDigits("xof")).isEqualTo(0)
        assertThat(Currencies.minorDigits("UGX")).isEqualTo(0)
        assertThat(Currencies.detect("Total XAF 1200")?.code).isEqualTo("XAF")
    }
}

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
    fun fr_before_an_amount_is_read_as_francs_but_only_as_a_hint() {
        val detected = Currencies.detect("Fr. 12,50")

        assertThat(detected?.code).isEqualTo("CHF")
        assertThat(detected?.confidence).isEqualTo(Currencies.UNSURE)
    }
}

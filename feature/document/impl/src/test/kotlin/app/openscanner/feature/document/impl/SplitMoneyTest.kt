// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The money editor starts from the stored value, split into its amount and its currency. */
class SplitMoneyTest {
    @Test
    fun `a stored amount with a currency is split into the amount and the currency`() {
        assertThat(splitMoney("12.50 EUR")).isEqualTo("12.50" to "EUR")
    }

    @Test
    fun `a stored amount with no currency has an empty currency`() {
        assertThat(splitMoney("7.00")).isEqualTo("7.00" to "")
    }

    @Test
    fun `no stored value starts the editor empty`() {
        assertThat(splitMoney(null)).isEqualTo("" to "")
        assertThat(splitMoney("   ")).isEqualTo("" to "")
    }
}

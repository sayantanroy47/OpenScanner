// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.rules

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TotalFinderTest {
    @Test
    fun `the amount on a total line is the total`() {
        val total = TotalFinder.find(listOf("CROMA ELECTRONICS", "Laptop stand 1,299.00", "Total 1299.00 EUR"))
        assertThat(total?.value).isEqualTo("1299.00")
    }

    @Test
    fun `a subtotal, a tax and a change are not the total`() {
        val lines = listOf("Subtotal 1000.00", "Tax 20.00", "Change 5.00", "Total 1020.00")
        assertThat(TotalFinder.find(lines)?.value).isEqualTo("1020.00")
    }

    @Test
    fun `a line that is only a tax on the total is not a total`() {
        assertThat(TotalFinder.find(listOf("Total tax 20.00"))).isNull()
    }

    @Test
    fun `a strong label such as grand total or amount due wins over a plain total`() {
        val lines = listOf("Total 5.00", "Item 1.00", "Grand total 7.00")
        assertThat(TotalFinder.find(lines)?.value).isEqualTo("7.00")
        assertThat(TotalFinder.find(listOf("Amount due 45,00 €"))?.value).isEqualTo("45.00")
    }

    @Test
    fun `a total that gives its tax too is the amount before the tax, not the tax`() {
        assertThat(TotalFinder.find(listOf("Gesamt 12,50 EUR inkl. 19% MwSt. 1,99"))?.value).isEqualTo("12.50")
        assertThat(TotalFinder.find(listOf("Total 12.50 (incl. 19% VAT 1.99)"))?.value).isEqualTo("12.50")
    }

    @Test
    fun `an amount in european notation is read as a number`() {
        assertThat(TotalFinder.find(listOf("Gesamt 1.299,50 EUR"))?.value).isEqualTo("1299.50")
    }

    @Test
    fun `a date on a total line is not taken for the amount`() {
        assertThat(TotalFinder.find(listOf("Total 05/10/2026"))).isNull()
        assertThat(TotalFinder.find(listOf("Total due 2026-10-05"))).isNull()
    }

    @Test
    fun `text with no total line has no total`() {
        assertThat(TotalFinder.find(listOf("Thank you for shopping", "Card 1234"))).isNull()
        assertThat(TotalFinder.find(emptyList())).isNull()
    }

    @Test
    fun `thousands grouped with a space are one amount (A11e)`() {
        assertThat(TotalFinder.find(listOf("Total 1 234,50 €"))?.value).isEqualTo("1234.50")
        assertThat(TotalFinder.find(listOf("Total 12 500 EUR"))?.value).isEqualTo("12500")
    }

    @Test
    fun `a total written with its tax in is the total (A11e)`() {
        assertThat(TotalFinder.find(listOf("Subtotal 100.00", "Total incl. VAT 120.00"))?.value).isEqualTo("120.00")
        assertThat(TotalFinder.find(listOf("Total HT 100,00", "Total TTC 120,00"))?.value).isEqualTo("120.00")
    }

    @Test
    fun `a hyphenated sub-total is not the total (A11e)`() {
        assertThat(TotalFinder.find(listOf("SUB-TOTAL 40.00", "TOTAL 45.00"))?.value).isEqualTo("45.00")
    }

    @Test
    fun `the field name the rules use is AMOUNT`() {
        assertThat(TotalFinder.FIELD).isEqualTo("AMOUNT")
    }
}

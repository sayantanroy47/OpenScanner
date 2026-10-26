// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.FinancialSource
import app.openscanner.core.model.ReadAmount
import app.openscanner.core.model.ReadBox
import app.openscanner.core.model.ReadLine
import app.openscanner.core.model.ReadText
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** R.14c: the boxes a read draws on the desk, the page the desk opens on, and the page a turn of the pager lands on. */
class ReadHighlightsTest {
    private val vendorBox = ReadBox(0.1f, 0.05f, 0.9f, 0.12f)
    private val totalBox = ReadBox(0.6f, 0.8f, 0.95f, 0.85f)
    private val itemBox = ReadBox(0.1f, 0.4f, 0.8f, 0.45f)

    @Test
    fun a_value_with_a_box_is_drawn_on_the_page_it_was_read_from() {
        val read = FinancialRead(
            source = FinancialSource.OCR,
            vendor = ReadText("Acme", 0.8f, pageIndex = 0, box = vendorBox),
            total = ReadAmount(1250, 0.9f, pageIndex = 1, box = totalBox),
        )

        assertThat(readBoxesOn(read, 0)).containsExactly(vendorBox)
        assertThat(readBoxesOn(read, 1)).containsExactly(totalBox)
        assertThat(readBoxesOn(read, 2)).isEmpty()
    }

    @Test
    fun a_value_read_without_a_position_has_no_mark() {
        val read = FinancialRead(source = FinancialSource.OCR, vendor = ReadText("Acme", 0.8f))

        assertThat(readMarks(read)).isEmpty()
    }

    @Test
    fun the_values_come_first_then_the_amounts_then_the_items() {
        val read = FinancialRead(
            source = FinancialSource.OCR,
            vendor = ReadText("Acme", 0.8f, box = vendorBox),
            total = ReadAmount(1250, 0.9f, box = totalBox),
            lines = listOf(ReadLine(description = "Tea", amountMinor = 300L, box = itemBox)),
        )

        assertThat(readMarks(read).map { it.box }).containsExactly(vendorBox, totalBox, itemBox).inOrder()
    }

    @Test
    fun the_desk_opens_on_the_earliest_page_a_value_is_read_from() {
        val read = FinancialRead(
            source = FinancialSource.OCR,
            vendor = ReadText("Acme", 0.8f, pageIndex = 2, box = vendorBox),
            total = ReadAmount(1250, 0.9f, pageIndex = 1, box = totalBox),
        )

        assertThat(firstReadPage(read)).isEqualTo(1)
    }

    @Test
    fun a_read_with_no_position_opens_on_the_first_page() {
        assertThat(firstReadPage(FinancialRead(source = FinancialSource.OCR))).isEqualTo(0)
    }

    @Test
    fun a_page_turn_stays_inside_the_pages_the_document_has() {
        assertThat(clampedPage(-1, 3)).isEqualTo(0)
        assertThat(clampedPage(1, 3)).isEqualTo(1)
        assertThat(clampedPage(5, 3)).isEqualTo(2)
        assertThat(clampedPage(4, 0)).isEqualTo(0)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.FinancialRead
import app.openscanner.core.model.FinancialSource
import app.openscanner.core.model.ReadAmount
import app.openscanner.core.model.ReadCheck
import app.openscanner.core.model.ReadLine
import app.openscanner.core.model.ReadText
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate

/** M2 6.2-04 and 6.2-01: the report's pages, the figures on them, and reading a receipt into a ledger suggestion. */
class ReportLayoutTest {
    private val columns = listOf(
        ReportColumn("Date", 2f),
        ReportColumn("Vendor", 3f),
        ReportColumn("Amount", 2f, alignRight = true),
    )

    @Test
    fun a_short_table_fits_on_one_page_with_its_title_and_summary() {
        val pages = ReportLayout.paginate(
            title = "Expense report",
            subtitle = "October",
            summary = listOf("Entries" to "2"),
            columns = columns,
            rows = listOf(listOf("2026-10-02", "Rail", "12.50"), listOf("2026-10-09", "Bistro", "45.99")),
        )

        assertThat(pages).hasSize(1)
        val texts = pages.single().texts.map { it.text }
        assertThat(texts).containsAtLeast("Expense report", "October", "Entries", "2", "Rail", "45.99")
    }

    @Test
    fun a_long_table_runs_over_pages_and_repeats_its_heading_on_each() {
        val rows = (1..120).map { listOf("2026-10-01", "Vendor $it", "1.00") }

        val pages = ReportLayout.paginate("Report", "Oct", emptyList(), columns, rows)

        assertThat(pages.size).isGreaterThan(1)
        pages.forEach { page -> assertThat(page.texts.map { it.text }).containsAtLeast("Date", "Vendor", "Amount") }
        val rowCount = pages.sumOf { page -> page.texts.count { it.text.startsWith("Vendor ") } }
        assertThat(rowCount).isEqualTo(120)
    }

    @Test
    fun a_summary_longer_than_a_page_runs_on_inside_the_margins_before_the_table_heading() {
        val summary = (1..60).map { "Category $it (EUR)" to "$it.00" }

        val pages = ReportLayout.paginate("Report", "Oct", summary, columns, listOf(listOf("2026-10-01", "Rail", "1.00")))

        assertThat(pages.size).isGreaterThan(1)
        pages.forEach { page ->
            page.texts.forEach { text -> assertThat(text.baseline).isAtMost(ReportLayout.PAGE_HEIGHT - ReportLayout.MARGIN) }
        }
        val placed = pages.sumOf { page -> page.texts.count { it.text.startsWith("Category ") } }
        assertThat(placed).isEqualTo(60)
        assertThat(pages.last().texts.map { it.text }).contains("Rail")
    }

    @Test
    fun every_row_is_placed_inside_the_page_margins() {
        val rows = (1..200).map { listOf("2026-10-01", "Vendor $it", "1.00") }

        val pages = ReportLayout.paginate("Report", "Oct", emptyList(), columns, rows)

        pages.forEach { page ->
            page.texts.forEach { text ->
                assertThat(text.baseline).isAtMost(ReportLayout.PAGE_HEIGHT - ReportLayout.MARGIN)
                assertThat(text.baseline).isAtLeast(ReportLayout.MARGIN)
            }
        }
    }

    @Test
    fun the_footer_totals_come_after_the_rows_and_are_bold() {
        val pages = ReportLayout.paginate(
            "Report",
            "Oct",
            emptyList(),
            columns,
            rows = listOf(listOf("2026-10-02", "Rail", "12.50")),
            footer = listOf(listOf("", "Total", "EUR 12.50")),
        )

        val rail = pages.single().texts.first { it.text == "Rail" }
        val total = pages.single().texts.first { it.text == "Total" }
        assertThat(total.baseline).isGreaterThan(rail.baseline)
        assertThat(total.bold).isTrue()
    }

    @Test
    fun the_rule_above_the_totals_is_on_the_page_the_totals_are_on_whatever_the_row_count() {
        (1..120).forEach { count ->
            val rows = (1..count).map { listOf("2026-10-01", "Vendor $it", "1.00") }

            val pages = ReportLayout.paginate("Report", "Oct", emptyList(), columns, rows, footer = listOf(listOf("", "Total", "EUR 1.00")))

            val totalsPage = pages.single { page -> page.texts.any { it.text == "Total" } }
            val total = totalsPage.texts.first { it.text == "Total" }
            // The table heading's rule, and the rule over the totals, both above the total itself.
            assertThat(totalsPage.rules.count { it < total.baseline }).isEqualTo(2)
        }
    }

    @Test
    fun a_right_aligned_figure_ends_at_its_column_edge() {
        val pages = ReportLayout.paginate("Report", "Oct", emptyList(), columns, listOf(listOf("d", "v", "9.99")))

        val figure = pages.single().texts.first { it.text == "9.99" }
        assertThat(figure.alignRight).isTrue()
        assertThat(figure.x).isGreaterThan(ReportLayout.PAGE_WIDTH / 2)
    }

    @Test
    fun a_cell_longer_than_its_column_is_cut_with_an_ellipsis_and_stays_on_one_line() {
        val long = "A very long vendor name that will not fit in a narrow column at all"

        // A narrow first column holds the long text, so it is the one that must be cut.
        val pages = ReportLayout.paginate(
            "Report",
            "Oct",
            emptyList(),
            listOf(ReportColumn("Vendor", 1f), ReportColumn("Code", 9f)),
            listOf(listOf(long, "x")),
        )

        val cell = pages.single().texts.first { it.text.endsWith("…") }
        assertThat(cell.text.length).isLessThan(long.length)
    }

    @Test
    fun a_table_needs_at_least_one_column() {
        val refused = runCatching { ReportLayout.paginate("t", "s", emptyList(), emptyList(), emptyList()) }

        assertThat(refused.isFailure).isTrue()
    }

    // ------------------------------------------------------------------ read to ledger

    private fun read(total: Long? = 1250, date: String? = "2026-10-03", currency: String? = "EUR", vendor: String? = "Acme") =
        FinancialRead(
            source = FinancialSource.OCR,
            vendor = vendor?.let { ReadText(it, 0.8f) },
            date = date?.let { ReadText(it, 0.7f) },
            currency = currency?.let { ReadText(it, 0.9f) },
            total = total?.let { ReadAmount(it, 0.85f) },
            tax = ReadAmount(190, 0.7f),
            lines = listOf(ReadLine("Coffee", amountMinor = 250)),
            checks = listOf(ReadCheck(app.openscanner.core.model.CheckRule.REQUIRED_FIELD, true, "total")),
        )

    @Test
    fun a_read_becomes_a_ledger_suggestion_with_its_total_tax_currency_and_date() {
        val draft = ReadToLedger.draft(
            read = read(),
            documentId = DocumentId("doc"),
            defaultCurrency = "GBP",
            fallbackVendor = "",
        )!!

        assertThat(draft.amountMinor).isEqualTo(1250L)
        assertThat(draft.taxMinor).isEqualTo(190L)
        assertThat(draft.currency).isEqualTo("EUR")
        assertThat(draft.occurredOn).isEqualTo(LocalDate.of(2026, 10, 3))
        assertThat(draft.vendor).isEqualTo("Acme")
        assertThat(draft.documentId).isEqualTo(DocumentId("doc"))
    }

    @Test
    fun a_read_with_no_total_suggests_no_entry() {
        val draft = ReadToLedger.draft(read(total = null), null, "EUR", "")

        assertThat(draft).isNull()
    }

    @Test
    fun a_read_missing_its_vendor_or_currency_falls_back_to_the_given_values() {
        val draft = ReadToLedger.draft(read(currency = null, vendor = null), null, "GBP", "Fallback")!!

        assertThat(draft.vendor).isEqualTo("Fallback")
        assertThat(draft.currency).isEqualTo("GBP")
    }

    @Test
    fun a_read_with_no_date_suggests_no_date_rather_than_today() {
        val draft = ReadToLedger.draft(read(date = null), null, "GBP", "")!!

        assertThat(draft.occurredOn).isNull()
    }

    @Test
    fun a_refund_suggests_a_negative_total_and_a_tax_with_the_same_sign() {
        val draft = ReadToLedger.draft(read(total = -1250), null, "EUR", "")!!

        assertThat(draft.amountMinor).isEqualTo(-1250L)
        assertThat(draft.taxMinor).isEqualTo(-190L)
    }

    @Test
    fun an_embedded_code_overrides_the_text_and_the_text_fills_only_what_the_code_lacks() {
        val fromText = read(total = 999, vendor = "Text guess", date = "2026-01-01")
        val embedded = FinancialRead(
            source = FinancialSource.UPI,
            vendor = ReadText("Cafe Blue", 1f),
            total = ReadAmount(12050, 1f),
            currency = ReadText("INR", 1f),
        )

        val merged = FinancialOverlay.merge(fromText, embedded)

        assertThat(merged.total?.minor).isEqualTo(12050L)
        assertThat(merged.vendor?.value).isEqualTo("Cafe Blue")
        assertThat(merged.date?.value).isEqualTo("2026-01-01")
        assertThat(merged.source).isEqualTo(FinancialSource.UPI)
        assertThat(merged.checks).isEqualTo(embedded.checks)
    }

    @Test
    fun with_no_text_read_the_embedded_read_is_the_result() {
        val embedded = FinancialRead(source = FinancialSource.SWISS_QR, total = ReadAmount(5, 1f))

        assertThat(FinancialOverlay.merge(null, embedded)).isEqualTo(embedded)
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.ExpenseCategory
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.ExpenseEntry
import app.openscanner.core.model.ExpenseId
import app.openscanner.engine.office.CsvReader
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.time.Instant

/** M2 6.2-04, FR-AI-012: report totals match the ledger, currencies are never added together, and the exports say the same. */
class ExpenseReportTest {
    private val travel = ExpenseCategory(ExpenseCategoryId("builtin-travel"), "travel", "Travel")
    private val meals = ExpenseCategory(ExpenseCategoryId("builtin-meals"), "meals", "Meals")
    private val categories = listOf(travel, meals)
    private val october = ReportRange(LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31))

    private var seq = 0
    private fun entry(
        on: String,
        amount: Long,
        currency: String = "EUR",
        category: ExpenseCategory? = travel,
        vendor: String = "Vendor",
        tax: Long? = null,
    ): ExpenseEntry {
        seq++
        return ExpenseEntry(
            id = ExpenseId("e$seq"),
            documentId = DocumentId("d$seq"),
            vendor = vendor,
            occurredOn = LocalDate.parse(on),
            amountMinor = amount,
            taxMinor = tax,
            currency = currency,
            categoryId = category?.id,
            note = "",
            createdAt = Instant.fromEpochMilliseconds(seq.toLong()),
            updatedAt = Instant.fromEpochMilliseconds(seq.toLong()),
        )
    }

    private val ledger = listOf(
        entry("2026-10-02", 1250, category = travel, vendor = "Rail", tax = 0),
        entry("2026-10-09", 4599, category = meals, vendor = "Bistro"),
        entry("2026-10-20", 900, category = null, vendor = "Shop"),
        entry("2026-10-21", 12000, currency = "JPY", category = travel, vendor = "Hotel Tokyo"),
        entry("2026-09-30", 7777, category = travel, vendor = "Outside range"),
        entry("2026-11-01", 8888, category = meals, vendor = "Next month"),
    )

    @Test
    fun the_report_holds_the_entries_of_its_range_oldest_first() {
        val report = ExpenseReport.build(ledger, categories, october, uncategorised = "None")

        assertThat(report.entries.map { it.vendor }).containsExactly("Rail", "Bistro", "Shop", "Hotel Tokyo").inOrder()
        assertThat(report.count).isEqualTo(4)
    }

    @Test
    fun the_report_total_in_each_currency_is_the_sum_of_the_ledger_entries_in_the_range() {
        val report = ExpenseReport.build(ledger, categories, october)

        val fromLedger = ledger.filter { october.contains(it.occurredOn) }
            .groupBy { it.currency }
            .mapValues { (_, rows) -> rows.sumOf { it.amountMinor } }
        assertThat(report.totalsByCurrency).isEqualTo(fromLedger)
        assertThat(report.totalsByCurrency).isEqualTo(mapOf("EUR" to 6749L, "JPY" to 12000L))
    }

    @Test
    fun the_category_totals_add_up_to_the_report_total_in_each_currency() {
        val report = ExpenseReport.build(ledger, categories, october, uncategorised = "None")

        val summed = report.byCategory.flatMap { it.totalsByCurrency.entries }
            .groupBy({ it.key }, { it.value })
            .mapValues { (_, values) -> values.sum() }
        assertThat(summed).isEqualTo(report.totalsByCurrency)
    }

    @Test
    fun a_currency_is_never_added_to_another() {
        val report = ExpenseReport.build(ledger, categories, october)

        assertThat(report.isMultiCurrency).isTrue()
        assertThat(report.totalsByCurrency.keys).containsExactly("EUR", "JPY")
    }

    @Test
    fun an_entry_with_no_category_is_listed_under_the_uncategorised_name_in_the_all_categories_report() {
        val report = ExpenseReport.build(ledger, categories, october, uncategorised = "No category")

        val none = report.byCategory.single { it.categoryId == null }
        assertThat(none.name).isEqualTo("No category")
        assertThat(none.totalsByCurrency).isEqualTo(mapOf("EUR" to 900L))
    }

    @Test
    fun an_entry_whose_category_was_deleted_joins_the_one_uncategorised_row() {
        val deleted = ExpenseCategory(ExpenseCategoryId("user-gone"), "gone", "Gone")
        val withLost = ledger + entry("2026-10-22", 500, category = deleted, vendor = "Lost")

        val report = ExpenseReport.build(withLost, categories, october, uncategorised = "None")

        val none = report.byCategory.filter { it.name == "None" }
        assertThat(none).hasSize(1)
        assertThat(none.single().categoryId).isNull()
        assertThat(none.single().totalsByCurrency).isEqualTo(mapOf("EUR" to 1400L))
        assertThat(none.single().count).isEqualTo(2)
    }

    @Test
    fun limiting_to_categories_keeps_only_entries_in_them_and_the_totals_follow() {
        val report = ExpenseReport.build(ledger, categories, october, categoryIds = setOf(meals.id))

        assertThat(report.entries.map { it.vendor }).containsExactly("Bistro")
        assertThat(report.totalsByCurrency).isEqualTo(mapOf("EUR" to 4599L))
        assertThat(report.byCategory.map { it.name }).containsExactly("Meals")
    }

    @Test
    fun an_empty_range_gives_an_empty_report_with_no_totals() {
        val report = ExpenseReport.build(ledger, categories, ReportRange(LocalDate.of(2025, 1, 1), LocalDate.of(2025, 1, 31)))

        assertThat(report.count).isEqualTo(0)
        assertThat(report.totalsByCurrency).isEmpty()
        assertThat(report.byCategory).isEmpty()
    }

    @Test
    fun a_range_that_ends_before_it_starts_is_refused() {
        val refused = runCatching { ReportRange(LocalDate.of(2026, 10, 2), LocalDate.of(2026, 10, 1)) }

        assertThat(refused.isFailure).isTrue()
    }

    @Test
    fun a_month_range_runs_from_its_first_day_to_its_last() {
        val range = ReportRange.ofMonth(YearMonth.of(2026, 2))

        assertThat(range.from).isEqualTo(LocalDate.of(2026, 2, 1))
        assertThat(range.to).isEqualTo(LocalDate.of(2026, 2, 28))
    }

    @Test
    fun the_csv_export_reads_back_with_the_same_entries_and_totals() {
        val report = ExpenseReport.build(ledger, categories, october, uncategorised = "None")

        val rows = CsvReader.parse(
            LedgerExport.csv(report, { id -> categories.firstOrNull { it.id == id }?.name ?: "None" }, bom = false)
                .toString(Charsets.UTF_8),
        )

        assertThat(rows.first()).isEqualTo(LedgerExport.HEADER)
        assertThat(rows.drop(1).take(4).map { it[1] }).containsExactly("Rail", "Bistro", "Shop", "Hotel Tokyo").inOrder()
        assertThat(rows[1][3]).isEqualTo("12.50")
        assertThat(rows.takeLast(2).map { it[0] + " " + it[3] + " " + it[5] })
            .containsExactly("Total 67.49 EUR", "Total 12000 JPY").inOrder()
    }

    @Test
    fun the_csv_export_can_start_with_a_byte_order_mark_for_spreadsheets() {
        val report = ExpenseReport.build(ledger, categories, october)

        val bytes = LedgerExport.csv(report, { "x" }, bom = true)

        assertThat(bytes.take(3)).containsExactly(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()).inOrder()
    }

    /** The words of a German screen, for the tests that check the words follow the labels. */
    private val german = ReportLabels(
        reportHeading = "Ausgabenbericht", period = "Zeitraum", entries = "Einträge", totals = "Summe", date = "Datum", vendor = "Händler",
        category = "Kategorie",
        amount = "Betrag",
        warrantyHeading = "Garantie",
        product = "Produkt",
        model = "Modell",
        serial = "Seriennummer",
        purchased = "Kaufdatum", months = "Monate", expires = "Endet", status = "Status", statusActive = "Gültig", statusSoon = "Bald",
        statusExpired = "Abgelaufen", item = "Posten", detail = "Angabe", receipt = "Beleg", photo = "Foto", linked = "Beigefügt",
        notLinked = "Nicht beigefügt", generated = "Erstellt am", receipts = "Belege", tax = "Steuer", currency = "Währung", note = "Notiz",
    )

    /** The text of each entry of a ZIP file, by its name. */
    private fun zipTexts(bytes: ByteArray): Map<String, String> = ZipInputStream(bytes.inputStream()).use { zip ->
        val texts = LinkedHashMap<String, String>()
        generateSequence { zip.nextEntry }.forEach { entry -> texts[entry.name] = zip.readBytes().toString(Charsets.UTF_8) }
        texts
    }

    @Test
    fun the_xlsx_headers_and_totals_follow_the_labels_while_the_csv_keeps_its_fixed_names() {
        val report = ExpenseReport.build(ledger, categories, october, uncategorised = "None")

        val texts = zipTexts(LedgerExport.xlsx(report, { "x" }, german))
        val strings = texts.getValue("xl/sharedStrings.xml")
        assertThat(strings).contains("Datum")
        assertThat(strings).contains("Währung")
        assertThat(strings).contains("Summe")
        assertThat(strings).doesNotContain(">Date<")

        val csv = CsvReader.parse(LedgerExport.csv(report, { "x" }, bom = false).toString(Charsets.UTF_8))
        assertThat(csv.first()).isEqualTo(LedgerExport.HEADER)
    }

    @Test
    fun the_csv_dates_stay_iso_so_they_sort_and_import() {
        val report = ExpenseReport.build(ledger, categories, october, uncategorised = "None")

        val rows = CsvReader.parse(LedgerExport.csv(report, { "x" }, bom = false).toString(Charsets.UTF_8))

        assertThat(rows[1][0]).isEqualTo("2026-10-02")
    }

    @Test
    fun the_pdf_ledger_shows_its_dates_in_the_locale_and_the_range_too() {
        val report = ExpenseReport.build(ledger, categories, october, uncategorised = "None")

        val pages = ReportPages.ledger(report, { "x" }, "None", german, Locale.GERMANY)
        val text = pages.flatMap { it.texts }.map { it.text }

        assertThat(text).contains("02.10.2026")
        assertThat(text).contains("01.10.2026 - 31.10.2026")
        assertThat(text.any { it.contains("2026-10-") }).isFalse()
    }

    @Test
    fun the_xlsx_export_is_a_zip_workbook_with_a_ledger_and_a_summary_sheet() {
        val report = ExpenseReport.build(ledger, categories, october)

        val bytes = LedgerExport.xlsx(report, { "x" }, german)

        assertThat(bytes.take(2)).containsExactly('P'.code.toByte(), 'K'.code.toByte()).inOrder()
        val workbook = ZipInputStream(bytes.inputStream()).use { zip ->
            val names = ArrayList<String>()
            var text = ""
            generateSequence { zip.nextEntry }.forEach { entry ->
                names += entry.name
                if (entry.name == "xl/workbook.xml") text = zip.readBytes().toString(Charsets.UTF_8)
            }
            names to text
        }
        assertThat(workbook.first).contains("xl/workbook.xml")
        assertThat(workbook.second).contains("name=\"Ledger\"")
        assertThat(workbook.second).contains("name=\"Summary\"")
    }

    @Test
    fun money_is_formatted_with_its_currencys_own_digits() {
        assertThat(MoneyFormat.plain(1250, "EUR")).isEqualTo("12.50")
        assertThat(MoneyFormat.plain(1250, "JPY")).isEqualTo("1250")
        assertThat(MoneyFormat.plain(5, "KWD")).isEqualTo("0.005")
        assertThat(MoneyFormat.plain(-250, "USD")).isEqualTo("-2.50")
    }
}

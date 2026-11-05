// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.engine.office.Cell
import app.openscanner.engine.office.CsvWriter
import app.openscanner.engine.office.Sheet
import app.openscanner.engine.office.XlsxWriter
import java.math.BigDecimal

/** An amount in minor units as the decimal a person reads: `1250` EUR is `12.50`, `1250` JPY is `1250`. Exact, never a float. */
object MoneyFormat {
    fun plain(minor: Long, currency: String): String = BigDecimal.valueOf(minor, Currencies.minorDigits(currency)).toPlainString()

    /** The same amount as a double, for a spreadsheet's number cell. Only for display; the text form is the exact one. */
    fun major(minor: Long, currency: String): Double = plain(minor, currency).toDouble()
}

/**
 * The ledger as a CSV or an XLSX file (M2 6.2-04, FR-AI-012).
 *
 * The entries come first, oldest first, each with its date, vendor, category, amount, tax, currency and note. The totals follow, one
 * row per currency, so a reader of the file sees the same sums the report shows. The XLSX file has a second sheet with each category's
 * totals per currency.
 */
object LedgerExport {
    val HEADER: List<String> = listOf("Date", "Vendor", "Category", "Amount", "Tax", "Currency", "Note")

    /** The rows of the CSV: the header, one row per entry, then one total row per currency. */
    fun csvRows(report: ExpenseReport, categoryName: (ExpenseCategoryId?) -> String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        rows += HEADER
        report.entries.forEach { entry ->
            rows += listOf(
                entry.occurredOn.toString(),
                entry.vendor,
                entry.categoryId?.let(categoryName).orEmpty(),
                MoneyFormat.plain(entry.amountMinor, entry.currency),
                entry.taxMinor?.let { MoneyFormat.plain(it, entry.currency) }.orEmpty(),
                entry.currency,
                entry.note,
            )
        }
        report.totalsByCurrency.forEach { (currency, total) ->
            rows += listOf("Total", "", "", MoneyFormat.plain(total, currency), "", currency, "")
        }
        return rows
    }

    fun csv(report: ExpenseReport, categoryName: (ExpenseCategoryId?) -> String, bom: Boolean = true): ByteArray =
        CsvWriter.bytes(csvRows(report, categoryName), bom = bom)

    /**
     * The XLSX workbook: a `Ledger` sheet with the entries and totals, and a `Summary` sheet with each category's totals. The header rows
     * and the Total rows take [labels], so a person who reads the workbook sees their own language; the CSV keeps the fixed [HEADER] so
     * accounting imports can map its columns by name (A12b-D01, option C).
     */
    fun xlsx(report: ExpenseReport, categoryName: (ExpenseCategoryId?) -> String, labels: ReportLabels): ByteArray {
        val ledger = ArrayList<List<Cell>>()
        ledger += listOf(labels.date, labels.vendor, labels.category, labels.amount, labels.tax, labels.currency, labels.note)
            .map { Cell.Text(it) }
        report.entries.forEach { entry ->
            ledger += listOf(
                Cell.Date(entry.occurredOn),
                Cell.Text(entry.vendor),
                Cell.Text(entry.categoryId?.let(categoryName).orEmpty()),
                Cell.Number(MoneyFormat.major(entry.amountMinor, entry.currency)),
                entry.taxMinor?.let { Cell.Number(MoneyFormat.major(it, entry.currency)) } ?: Cell.Text(""),
                Cell.Text(entry.currency),
                Cell.Text(entry.note),
            )
        }
        report.totalsByCurrency.forEach { (currency, total) ->
            ledger += listOf(
                Cell.Text(labels.totals),
                Cell.Text(""),
                Cell.Text(""),
                Cell.Number(MoneyFormat.major(total, currency)),
                Cell.Text(""),
                Cell.Text(currency),
                Cell.Text(""),
            )
        }
        val summary = ArrayList<List<Cell>>()
        summary += listOf(labels.category, labels.currency, labels.totals, labels.entries).map { Cell.Text(it) }
        report.byCategory.forEach { category ->
            category.totalsByCurrency.forEach { (currency, total) ->
                summary += listOf(
                    Cell.Text(category.name),
                    Cell.Text(currency),
                    Cell.Number(MoneyFormat.major(total, currency)),
                    Cell.Number(category.count.toDouble()),
                )
            }
        }
        return XlsxWriter.write(
            listOf(
                Sheet(name = "Ledger", rows = ledger, headerRow = true),
                Sheet(name = "Summary", rows = summary, headerRow = true),
            ),
        )
    }
}

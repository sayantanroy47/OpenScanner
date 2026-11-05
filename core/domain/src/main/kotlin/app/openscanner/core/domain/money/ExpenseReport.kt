// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.money

import app.openscanner.core.model.ExpenseCategory
import app.openscanner.core.model.ExpenseCategoryId
import app.openscanner.core.model.ExpenseEntry
import java.time.LocalDate

/** An inclusive range of dates a report covers. [to] is never before [from]. */
data class ReportRange(val from: LocalDate, val to: LocalDate) {
    init {
        require(!to.isBefore(from)) { "a report ends on or after the day it starts: $from .. $to" }
    }

    fun contains(date: LocalDate): Boolean = !date.isBefore(from) && !date.isAfter(to)

    companion object {
        /** The range from the first of [month] to its last day, for the report's "this month" choice. */
        fun ofMonth(month: java.time.YearMonth): ReportRange = ReportRange(month.atDay(1), month.atEndOfMonth())
    }
}

/**
 * The totals of one category: its name, the sum in each currency (in minor units, keyed by ISO code, sorted by code), and how many
 * entries it holds. A category with no entries in the range is not listed.
 */
data class CategoryTotal(
    val categoryId: ExpenseCategoryId?,
    val name: String,
    val totalsByCurrency: Map<String, Long>,
    val count: Int,
)

/**
 * An expense report over a date range and, optionally, a set of categories (M2 6.2-04, FR-AI-012).
 *
 * Every total is computed from [entries], the same list the report shows, so the totals and the entries cannot disagree: the sum of
 * [totalsByCurrency] is the sum of the entries' amounts in each currency, and the sum of [byCategory] is that same sum. Amounts in
 * different currencies are never added together; a report that holds two currencies lists a total for each.
 *
 * @param categoryIds the categories the report is limited to, or null for all of them. An entry with no category is included only in
 *   the all-categories report, under [uncategorised] in the category list.
 */
data class ExpenseReport(
    val range: ReportRange,
    val categoryIds: Set<ExpenseCategoryId>?,
    val entries: List<ExpenseEntry>,
    val byCategory: List<CategoryTotal>,
    val totalsByCurrency: Map<String, Long>,
    val count: Int,
) {
    /** True when the report holds more than one currency, so no single grand total is meaningful on its own. */
    val isMultiCurrency: Boolean get() = totalsByCurrency.size > 1

    companion object {
        /**
         * The report of [all] entries: the ones dated in [range], limited to [categoryIds] when given, oldest first. [names] gives each
         * category's name, which the report shows; an entry whose category is not in [names] is listed under its own name, [uncategorised].
         */
        fun build(
            all: List<ExpenseEntry>,
            categories: List<ExpenseCategory>,
            range: ReportRange,
            categoryIds: Set<ExpenseCategoryId>? = null,
            uncategorised: String = "",
        ): ExpenseReport {
            val entries = all
                .filter { range.contains(it.occurredOn) }
                .filter { entry -> categoryIds == null || entry.categoryId?.let { it in categoryIds } == true }
                .sortedWith(compareBy<ExpenseEntry> { it.occurredOn }.thenBy { it.createdAt })
            val names = categories.associate { it.id to it.name }
            // An entry whose category is gone (deleted since it was filed) counts as uncategorised, so the report lists one
            // uncategorised row, not one per lost category, all under the same name.
            val byCategory = entries.groupBy { entry -> entry.categoryId?.takeIf { it in names } }.map { (categoryId, rows) ->
                CategoryTotal(
                    categoryId = categoryId,
                    name = categoryId?.let { names[it] } ?: uncategorised,
                    totalsByCurrency = sumByCurrency(rows),
                    count = rows.size,
                )
            }.sortedWith(compareBy<CategoryTotal> { it.name.lowercase() }.thenBy { it.categoryId?.value.orEmpty() })
            return ExpenseReport(
                range = range,
                categoryIds = categoryIds,
                entries = entries,
                byCategory = byCategory,
                totalsByCurrency = sumByCurrency(entries),
                count = entries.size,
            )
        }

        /** The sum of [rows]' amounts in each currency, keyed by code and sorted by code. */
        fun sumByCurrency(rows: List<ExpenseEntry>): Map<String, Long> = rows
            .groupBy { it.currency }
            .mapValues { (_, same) -> same.sumOf { it.amountMinor } }
            .toSortedMap()
    }
}

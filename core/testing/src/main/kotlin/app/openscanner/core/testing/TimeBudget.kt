// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.testing

/**
 * A host test's time budget, stretched on a slower machine.
 *
 * The budgets in the performance tests (the vector index, the library queries, naming, the rules) were set on the development
 * workstation, where they mean "this is as fast as it should be". A CI runner has a fraction of its cores and is shared, so the same
 * code takes several times as long there without anything having got slower. CI sets `OPENSCANNER_PERF_SLACK` (a factor, 4 on
 * GitHub's runners) and every budget is multiplied by it; on a workstation the variable is unset and the budget is exact.
 */
object TimeBudget {
    /** The factor budgets are stretched by: `OPENSCANNER_PERF_SLACK`, or 1. */
    val slack: Double = System.getenv("OPENSCANNER_PERF_SLACK")?.toDoubleOrNull()?.takeIf { it >= 1.0 } ?: 1.0

    /** [budget] milliseconds, stretched by [slack]. */
    fun millis(budget: Long): Long = (budget * slack).toLong()

    /** [budget] milliseconds, stretched by [slack]. */
    fun millis(budget: Double): Double = budget * slack

    /** [budget] nanoseconds, stretched by [slack]. */
    fun nanos(budget: Long): Long = (budget * slack).toLong()
}

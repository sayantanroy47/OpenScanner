// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import app.openscanner.core.navigation.ExpenseReportRoute
import app.openscanner.core.navigation.LedgerRoute
import app.openscanner.core.navigation.ReceiptReadRoute
import app.openscanner.core.navigation.WarrantiesRoute
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** The money entries in the Tools hub: which screen each opens, and which of them needs a document first. */
class MoneyToolsTest {
    @Test
    fun the_read_tool_needs_a_document_and_opens_the_read_of_that_document() {
        val tool = ReadReceiptTool()

        assertThat(tool.needsDocument).isTrue()
        assertThat(tool.routeFor(null)).isNull()
        assertThat(tool.routeFor("doc-7")).isEqualTo(ReceiptReadRoute(documentId = "doc-7"))
    }

    @Test
    fun the_ledger_the_report_and_the_warranties_open_without_a_document() {
        assertThat(LedgerTool().needsDocument).isFalse()
        assertThat(LedgerTool().routeFor(null)).isEqualTo(LedgerRoute)
        assertThat(ExpenseReportTool().routeFor(null)).isEqualTo(ExpenseReportRoute)
        assertThat(WarrantiesTool().routeFor(null)).isEqualTo(WarrantiesRoute)
    }

    @Test
    fun every_money_tool_has_its_own_stable_id() {
        val ids = listOf(LedgerTool(), ExpenseReportTool(), WarrantiesTool(), ReadReceiptTool()).map { it.id }

        assertThat(ids).containsNoDuplicates()
        assertThat(ids).hasSize(4)
    }
}

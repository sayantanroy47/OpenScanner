// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.navigation.ExpenseReportRoute
import app.openscanner.core.navigation.LedgerRoute
import app.openscanner.core.navigation.ReceiptReadRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import app.openscanner.core.navigation.WarrantiesRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * The expense ledger (FR-AI-012): what was paid, where and when. It needs no document, so it opens straight away.
 */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class LedgerTool : ToolDescriptor {
    override val id: String = "money.ledger"
    override val group: ToolGroup = ToolGroup.RECORDS
    override val titleRes: Int = R.string.os_feature_money_impl_ledger_title
    override val subtitleRes: Int = R.string.os_feature_money_impl_ledger_subtitle
    override val icon: ImageVector = OsIcons.Book
    override val order: Int = 40

    override fun routeFor(documentId: String?): NavKey = LedgerRoute
}

/**
 * The expense report (FR-AI-012): a date range and categories, with totals, and CSV, XLSX or PDF export.
 */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class ExpenseReportTool : ToolDescriptor {
    override val id: String = "money.report"
    override val group: ToolGroup = ToolGroup.RECORDS
    override val titleRes: Int = R.string.os_feature_money_impl_report_title
    override val subtitleRes: Int = R.string.os_feature_money_impl_tool_report_subtitle
    override val icon: ImageVector = OsIcons.Report
    override val order: Int = 41

    override fun routeFor(documentId: String?): NavKey = ExpenseReportRoute
}

/**
 * The warranty tracker (FR-AI-013): when each product's cover ends, and the claim pack for a claim.
 */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class WarrantiesTool : ToolDescriptor {
    override val id: String = "money.warranties"
    override val group: ToolGroup = ToolGroup.RECORDS
    override val titleRes: Int = R.string.os_feature_money_impl_warranties_title
    override val subtitleRes: Int = R.string.os_feature_money_impl_tool_warranties_subtitle
    override val icon: ImageVector = OsIcons.Shield
    override val order: Int = 42

    override fun routeFor(documentId: String?): NavKey = WarrantiesRoute
}

/**
 * Read the totals, tax and line items of a receipt or invoice, with their checks (FR-AI-008). The person chooses the document first.
 */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class ReadReceiptTool : ToolDescriptor {
    override val id: String = "money.read"
    override val group: ToolGroup = ToolGroup.RECORDS
    override val titleRes: Int = R.string.os_feature_money_impl_action_read
    override val subtitleRes: Int = R.string.os_feature_money_impl_tool_read_subtitle
    override val icon: ImageVector = OsIcons.Receipt
    override val order: Int = 20
    override val needsDocument: Boolean = true

    override fun routeFor(documentId: String?): NavKey? = documentId?.let { ReceiptReadRoute(documentId = it) }
}

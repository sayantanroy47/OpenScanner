// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.navigation.DoMoreRanking
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.ExpenseRoute
import app.openscanner.core.navigation.ReceiptReadRoute
import app.openscanner.core.navigation.WarrantyRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.SingleIn

/*
 * The money tools on a document's "Do more" sheet (R.6). A receipt leads with Read totals and Add to expenses (the ranking table in
 * [DoMoreRanking]); both apply to receipts only, and the Tools stop still lists them for any document.
 */

/** Read the totals, tax and line items of a receipt, from its document (FR-AI-008). */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object ReadReceiptDocumentAction : DocumentAction {
    override val id: String = DoMoreRanking.READ_RECEIPT
    override val order: Int = 20
    override val labelRes: Int = R.string.os_feature_money_impl_action_read_totals
    override val icon: ImageVector get() = OsIcons.Receipt
    override fun isAvailable(document: Document): Boolean =
        DoMoreRanking.shapeOf(document) == DoMoreRanking.Shape.RECEIPT
    override fun destination(document: Document): NavKey = ReceiptReadRoute(documentId = document.id.value)
}

/**
 * Keep a receipt for a warranty (R.6 gap): a new warranty opens with this document as its receipt, and the product named after it
 * (FR-AI-013). It applies to receipts only; [DoMoreRanking] does not list it, so it is an ordinary row on a receipt's sheet.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object KeepForWarrantyDocumentAction : DocumentAction {
    override val id: String = KEEP_WARRANTY_ID
    override val order: Int = 22
    override val labelRes: Int = R.string.os_feature_money_impl_action_keep_warranty
    override val icon: ImageVector get() = OsIcons.Shield
    override fun isAvailable(document: Document): Boolean =
        DoMoreRanking.shapeOf(document) == DoMoreRanking.Shape.RECEIPT
    override fun destination(document: Document): NavKey = WarrantyRoute(documentId = document.id.value)
}

/** Add a receipt to the expense ledger, with the editor opened on its document (FR-AI-012). */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object AddExpenseDocumentAction : DocumentAction {
    override val id: String = DoMoreRanking.ADD_EXPENSE
    override val order: Int = 21
    override val labelRes: Int = R.string.os_feature_money_impl_action_add_expense
    override val icon: ImageVector get() = OsIcons.Add
    override fun isAvailable(document: Document): Boolean =
        DoMoreRanking.shapeOf(document) == DoMoreRanking.Shape.RECEIPT
    override fun destination(document: Document): NavKey = ExpenseRoute(documentId = document.id.value)
}

/** The id of the "Keep for a warranty" action, which [DoMoreRanking] does not rank, so it is an ordinary row. */
private const val KEEP_WARRANTY_ID: String = "money.keep-warranty"

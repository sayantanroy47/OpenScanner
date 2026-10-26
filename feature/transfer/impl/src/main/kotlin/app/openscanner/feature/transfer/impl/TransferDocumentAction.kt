// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.TransferRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.ElementsIntoSet
import dev.zacsweers.metro.Provides

/**
 * "Send to a computer" on a document's Do more sheet (R.6 gap, R.14b). The screen opens with this document already chosen, so the
 * person sends it without picking it again.
 */
object TransferDocumentAction : DocumentAction {
    override val id: String = "transfer.document"
    override val order: Int = 70
    override val labelRes: Int = R.string.os_feature_transfer_impl_tool_title
    override val icon: ImageVector get() = OsIcons.Computer

    /**
     * Offered only for a document the transfer screen can list: a sensitive, trashed or empty document is not in its list, so the action
     * would open the screen with nothing chosen and no reason why.
     */
    override fun isAvailable(document: Document): Boolean = !document.sensitive && !document.isTrashed && document.pageCount > 0

    override fun destination(document: Document): NavKey = TransferRoute(documentId = document.id.value)
}

/**
 * The document action is offered only when [TransferPolicy] allows Wi-Fi transfer, the same gate as the Tools hub's tool (see
 * [TransferToolBindings]): a device that cannot send to a computer never lists it on a document either.
 */
@ContributesTo(AppScope::class)
interface TransferActionBindings {
    @Provides
    @ElementsIntoSet
    fun transferActions(policy: TransferPolicy): Set<DocumentAction> =
        if (runCatching { policy.allowed() }.getOrDefault(false)) setOf(TransferDocumentAction) else emptySet()
}

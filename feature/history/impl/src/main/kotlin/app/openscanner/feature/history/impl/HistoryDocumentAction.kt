// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.history.impl

import androidx.compose.ui.graphics.vector.ImageVector
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.DocumentHistoryRoute
import app.openscanner.core.navigation.NavKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.SingleIn

/**
 * The version history as a document action (FR-LIB-012, phase 5.5), contributed the way the other document tools are (ADR-0014). Every
 * document has versions once it has been changed, so the action is offered for scans and PDFs alike.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object HistoryDocumentAction : DocumentAction {
    override val id: String = "document.history"
    override val order: Int = 80
    override val labelRes: Int = R.string.os_feature_history_impl_action_history
    override val icon: ImageVector get() = OsIcons.Undo
    override fun isAvailable(document: Document): Boolean = true
    override fun destination(document: Document): NavKey = DocumentHistoryRoute(documentId = document.id.value)
}

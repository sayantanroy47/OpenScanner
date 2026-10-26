// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.tools.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.navigation.DoMoreRanking
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.VerifyRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.SingleIn

/**
 * Check an evidence scan's record against its pages (FR-SEC-005), from the document's "Do more" sheet (R.6). An evidence scan leads
 * with it; no other document is offered it.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object VerifyDocumentAction : DocumentAction {
    override val id: String = DoMoreRanking.CHECK_EVIDENCE
    override val order: Int = 20
    override val labelRes: Int = R.string.os_feature_tools_impl_tool_verify_title
    override val icon: ImageVector get() = OsIcons.Shield
    override fun isAvailable(document: Document): Boolean =
        DoMoreRanking.shapeOf(document) == DoMoreRanking.Shape.EVIDENCE
    override fun destination(document: Document): NavKey = VerifyRoute(documentId = document.id.value)
}

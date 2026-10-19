// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.navigation.DocumentAction
import app.openscanner.core.navigation.ShareRoute
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.SingleIn

/**
 * Share and send for a PDF document, first in the viewer's tools (FR-SND-001). A PDF document opens in the viewer rather than on
 * the document screen, which is where a scan's Share button is, so without this an imported or migrated PDF could not be shared or
 * sent to a destination at all. A scan already has its button, so the action is offered for PDF documents only.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object ShareDocumentAction : DocumentAction {
    override val id: String = "document.share"

    /** Before every page tool: sending a document on is the commonest thing done with one. */
    override val order: Int = -100
    override val labelRes: Int = R.string.os_feature_sendto_impl_action_share
    override val icon: ImageVector get() = OsIcons.Share
    override fun isAvailable(document: Document): Boolean = document.kind == DocumentKind.PDF
    override fun destination(document: Document): NavKey = ShareRoute(documentId = document.id.value)
}

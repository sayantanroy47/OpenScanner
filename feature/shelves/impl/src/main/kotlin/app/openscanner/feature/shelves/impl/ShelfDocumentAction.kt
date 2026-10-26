// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.model.Document
import app.openscanner.core.navigation.CardRoute
import app.openscanner.core.navigation.DoMoreRanking
import app.openscanner.core.navigation.DocumentAction
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.SingleIn

/**
 * Add an ID, passport or card to the IDs and cards shelf, from its document's "Do more" sheet (R.6). It applies to identity papers
 * only, where [DoMoreRanking] leads with it; everywhere else it is not offered.
 */
@ContributesIntoSet(AppScope::class)
@SingleIn(AppScope::class)
object AddCardDocumentAction : DocumentAction {
    override val id: String = DoMoreRanking.ADD_CARD
    override val order: Int = 50
    override val labelRes: Int = R.string.os_feature_shelves_impl_action_add_card
    override val icon: ImageVector get() = OsIcons.IdCard
    override fun isAvailable(document: Document): Boolean =
        DoMoreRanking.shapeOf(document) == DoMoreRanking.Shape.IDENTITY
    override fun destination(document: Document): NavKey = CardRoute(documentId = document.id.value)
}

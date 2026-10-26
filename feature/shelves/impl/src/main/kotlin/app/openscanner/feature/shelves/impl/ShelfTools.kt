// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.navigation.KitsRoute
import app.openscanner.core.navigation.PeopleRoute
import app.openscanner.core.navigation.ShelfRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/*
 * The shelves in the Tools hub (M6 6.6). The cards shelf was reachable only from its Home tile, and the tile is pinned from inside the
 * shelf, so on a new install neither the shelf nor the people and kits behind it could be reached at all. The hub lists every tool,
 * these included; pinning the shelf to Home stays the shortcut (FR-UX-013).
 */

/** The IDs and cards shelf (FR-LIB-014): a card at a till in two taps. */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class ShelfTool : ToolDescriptor {
    override val id: String = "shelves.cards"
    override val group: ToolGroup = ToolGroup.RECORDS
    override val titleRes: Int = R.string.os_feature_shelves_impl_shelf_title
    override val subtitleRes: Int = R.string.os_feature_shelves_impl_shelf_subtitle
    override val icon: ImageVector = OsIcons.IdCard
    override val order: Int = 50

    override fun routeFor(documentId: String?): NavKey = ShelfRoute
}

/** People, pets, vehicles and the home, each with its documents (FR-LIB-015). */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class PeopleTool : ToolDescriptor {
    override val id: String = "shelves.people"
    override val group: ToolGroup = ToolGroup.RECORDS
    override val titleRes: Int = R.string.os_feature_shelves_impl_people_title
    override val subtitleRes: Int = R.string.os_feature_shelves_impl_people_subtitle
    override val icon: ImageVector = OsIcons.Folder
    override val order: Int = 51

    override fun routeFor(documentId: String?): NavKey = PeopleRoute
}

/** Application kits (FR-LIB-016): everything one application needs, in one file under a size cap. */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class KitsTool : ToolDescriptor {
    override val id: String = "shelves.kits"
    override val group: ToolGroup = ToolGroup.RECORDS
    override val titleRes: Int = R.string.os_feature_shelves_impl_kits_title
    override val subtitleRes: Int = R.string.os_feature_shelves_impl_kits_subtitle
    override val icon: ImageVector = OsIcons.Pages
    override val order: Int = 52
    override val folded: Boolean = true

    override fun routeFor(documentId: String?): NavKey = KitsRoute
}

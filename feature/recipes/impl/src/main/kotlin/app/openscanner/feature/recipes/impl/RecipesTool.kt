// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation3.runtime.NavKey
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.navigation.RecipesRoute
import app.openscanner.core.navigation.ToolDescriptor
import app.openscanner.core.navigation.ToolGroup
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/** Saved PDF recipes: a chain of tools run on many documents at once (FR-WFL-003). The list is the whole tool, so it needs no document. */
@ContributesIntoSet(AppScope::class, binding<ToolDescriptor>())
@SingleIn(AppScope::class)
@Inject
class RecipesTool : ToolDescriptor {
    override val id: String = "recipes"
    override val group: ToolGroup = ToolGroup.ORGANIZE
    override val titleRes: Int = R.string.os_feature_recipes_impl_tool_title
    override val subtitleRes: Int = R.string.os_feature_recipes_impl_tool_subtitle
    override val icon: ImageVector = OsIcons.Sliders
    override val order: Int = 90

    override fun routeFor(documentId: String?): NavKey? = RecipesRoute()
}

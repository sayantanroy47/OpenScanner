// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import app.openscanner.core.data.rules.AutomationTrash
import app.openscanner.core.data.rules.RuleStore
import app.openscanner.core.data.trash.TrashKindHandler
import app.openscanner.core.model.AutomationTrashKinds
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashKinds
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/*
 * Automations in Trash (Milestone R D3, R.7). Put back returns one to its old place in the order; Delete forever has nothing more
 * to remove, because the Trash row is all that is left of it (its log stays, as the record of what it did). Rules and recipes
 * deleted before R.7 keep their rows' kinds, so each has a handler that puts it back as the automation it now is.
 */

/** An automation deleted since R.7. */
@ContributesIntoSet(AppScope::class, binding<TrashKindHandler>())
@SingleIn(AppScope::class)
@Inject
class AutomationTrashHandler(store: RuleStore) : TrashKindHandler {
    private val automations = AutomationTrash(store)

    override val kind: String = AutomationTrashKinds.AUTOMATION
    override val labelRes: Int = R.string.os_feature_rules_impl_trash_kind

    override suspend fun putBack(item: TrashItem): Boolean = automations.putBack(item)

    override suspend fun deleteForever(item: TrashItem) = Unit
}

/** A rule deleted before R.7: it comes back as the automation it converts to. */
@ContributesIntoSet(AppScope::class, binding<TrashKindHandler>())
@SingleIn(AppScope::class)
@Inject
class RuleTrashHandler(store: RuleStore) : TrashKindHandler {
    private val automations = AutomationTrash(store)

    override val kind: String = TrashKinds.RULE
    override val labelRes: Int = R.string.os_feature_rules_impl_trash_kind

    override suspend fun putBack(item: TrashItem): Boolean = automations.putBack(item)

    override suspend fun deleteForever(item: TrashItem) = Unit
}

/** A recipe deleted before R.7 (its row holds the recipe file): it comes back as a "When I tap Run" automation. */
@ContributesIntoSet(AppScope::class, binding<TrashKindHandler>())
@SingleIn(AppScope::class)
@Inject
class RecipeTrashHandler(store: RuleStore) : TrashKindHandler {
    private val automations = AutomationTrash(store)

    override val kind: String = TrashKinds.RECIPE
    override val labelRes: Int = R.string.os_feature_rules_impl_trash_kind

    override suspend fun putBack(item: TrashItem): Boolean = automations.putBack(item)

    override suspend fun deleteForever(item: TrashItem) = Unit
}

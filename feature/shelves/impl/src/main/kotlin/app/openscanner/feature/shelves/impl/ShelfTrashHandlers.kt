// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import app.openscanner.core.data.kit.KitRepository
import app.openscanner.core.data.people.PersonRepository
import app.openscanner.core.data.trash.TrashKindHandler
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashKinds
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding

/**
 * People in Trash (Milestone R D3). Put back returns the entity with its assignments to the documents that still exist; Delete
 * forever has nothing more to remove, because the documents were never touched.
 */
@ContributesIntoSet(AppScope::class, binding<TrashKindHandler>())
@SingleIn(AppScope::class)
@Inject
class PersonTrashHandler(private val people: PersonRepository) : TrashKindHandler {
    override val kind: String = TrashKinds.PERSON
    override val labelRes: Int = R.string.os_feature_shelves_impl_trash_kind_person

    override suspend fun putBack(item: TrashItem): Boolean = people.putBack(item)

    override suspend fun deleteForever(item: TrashItem) = Unit
}

/** Application kits in Trash (Milestone R D3). Put back returns the kit with its checklist; the documents were never touched. */
@ContributesIntoSet(AppScope::class, binding<TrashKindHandler>())
@SingleIn(AppScope::class)
@Inject
class KitTrashHandler(private val kits: KitRepository) : TrashKindHandler {
    override val kind: String = TrashKinds.KIT
    override val labelRes: Int = R.string.os_feature_shelves_impl_trash_kind_kit

    override suspend fun putBack(item: TrashItem): Boolean = kits.putBack(item)

    override suspend fun deleteForever(item: TrashItem) = Unit
}

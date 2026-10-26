// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.trash

import app.openscanner.core.model.TrashFilter
import app.openscanner.core.model.TrashItem

/**
 * Puts one kind of thing back from Trash, or deletes it for good (Milestone R D3).
 *
 * The feature that owns a kind contributes one, with `@ContributesIntoSet(AppScope::class, binding<TrashKindHandler>())`,
 * and [TrashRepository] calls it from the Trash screen, from an Undo, and from the 30-day purge. The handler lives where
 * the kind lives (the rules feature restores a rule, the document feature a page), so no feature knows another's data.
 *
 * Both calls must be **idempotent**: a process death between the handler and the row's removal runs the handler again,
 * and either can find the thing already back or already gone. Neither is a failure.
 */
interface TrashKindHandler {
    /** The kind this handles, one of `TrashKinds`. Stable: it is persisted in every row. */
    val kind: String

    /**
     * The row's kind in the Trash list, as a string resource of the owning module ("Rule", "Page", "Destination"). The
     * Trash screen resolves it, so the word follows the person's language rather than the language of the delete.
     */
    val labelRes: Int

    /** The filter the kind is listed under: [TrashFilter.PAGES] for pages, [TrashFilter.OTHER] for everything else. */
    val filter: TrashFilter get() = TrashFilter.OTHER

    /**
     * Puts [item] back where it was: the page into its document at its old place, the rule into Rules. True once it is
     * back (or was already); false when it cannot go back (its document was deleted forever), and the item then stays in
     * Trash, where it can still be deleted. Throwing counts as false.
     */
    suspend fun putBack(item: TrashItem): Boolean

    /** Deletes [item] for good: its files and anything else only it held. The row itself is [TrashRepository]'s. */
    suspend fun deleteForever(item: TrashItem)
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.automation.impl

import app.openscanner.core.data.trash.TrashKindHandler
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashItemId
import app.openscanner.core.model.TrashKinds
import app.openscanner.core.security.SecretVault
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import java.util.UUID

/**
 * The automation key and Trash (Milestone R D3, the redesign's Y2): "Make a new key" sends the old key to Trash instead of
 * losing it, and Put back makes it the current key again.
 *
 * - **A key in Trash does not work.** The guard checks only the vault's current key ([AutomationKey.VAULT_NAME]); a trashed
 *   key sits in the vault under a name of its own, so a request that carries it is refused like any wrong key.
 * - **The key is never written in the clear into Trash.** The Trash row holds the vault name the old key was moved to, not
 *   the key; Delete forever and the 30-day purge remove that vault entry.
 * - **Putting a key back swaps the two keys.** The current key (the one "Make a new key" made) goes to Trash in its place, so
 *   nothing is lost either way: apps set up with the newer key stop working until it is put back, and the person is told so.
 *
 * @param trash the Trash, read lazily: Trash's handlers include this class's handler, so the two cannot be built in order.
 * @param titleOfOldKey the Trash row's name for a key that was replaced ("Old automation key").
 */
class AutomationKeyTrash(
    private val vault: SecretVault,
    private val trash: () -> TrashRepository,
    private val titleOfOldKey: () -> String,
) {
    /** The key that works now, or null when none has been made. */
    fun current(): String? = vault.read(AutomationKey.VAULT_NAME)?.takeIf { AutomationKey.isWellFormed(it) }

    /**
     * "Make a new key": the current key, if there is one, goes to Trash (its vault copy first, then the row), then a new key
     * is made. Returns the old key's Trash item, for the snackbar's Undo, or null when there was no key to replace.
     */
    suspend fun replace(): TrashItemId? {
        val old = current()
        val item = old?.let { moveToTrash(it) }
        vault.write(AutomationKey.VAULT_NAME, AutomationKey.generate())
        return item?.id
    }

    /** Put back: the trashed key becomes the current key, and the current key goes to Trash in its place. */
    suspend fun putBack(item: TrashItem): Boolean {
        val old = vault.read(item.ownerRef)?.takeIf { AutomationKey.isWellFormed(it) } ?: return false
        current()?.takeIf { it != old }?.let { moveToTrash(it) }
        vault.write(AutomationKey.VAULT_NAME, old)
        vault.delete(item.ownerRef)
        return true
    }

    /** Delete forever and the purge: the trashed key's vault entry goes. */
    fun deleteForever(item: TrashItem) {
        vault.delete(item.ownerRef)
    }

    private suspend fun moveToTrash(key: String): TrashItem {
        val name = TRASHED_PREFIX + UUID.randomUUID()
        vault.write(name, key)
        return try {
            trash().add(kind = TrashKinds.AUTOMATION_KEY, ownerRef = name, title = titleOfOldKey(), payload = "{}")
        } catch (failure: Throwable) {
            // Without a Trash row the copy could never be put back or deleted, so it is removed rather than left in the vault.
            vault.delete(name)
            throw failure
        }
    }

    companion object {
        /** The vault names a trashed key is kept under: never [AutomationKey.VAULT_NAME], so the guard never accepts it. */
        const val TRASHED_PREFIX: String = "automation.key.trashed."
    }
}

/** The automation key in Trash (Milestone R D3). The work is [AutomationService]'s, which owns the key. */
@ContributesIntoSet(AppScope::class, binding<TrashKindHandler>())
@SingleIn(AppScope::class)
@Inject
class AutomationKeyTrashHandler(private val service: Lazy<AutomationService>) : TrashKindHandler {
    override val kind: String = TrashKinds.AUTOMATION_KEY
    override val labelRes: Int = R.string.os_feature_automation_impl_trash_kind_key

    override suspend fun putBack(item: TrashItem): Boolean = service.value.putBackKey(item)

    override suspend fun deleteForever(item: TrashItem) = service.value.deleteKeyForever(item)
}

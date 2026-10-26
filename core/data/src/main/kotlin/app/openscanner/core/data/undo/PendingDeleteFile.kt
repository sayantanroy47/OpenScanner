// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.undo

import app.openscanner.core.datastore.TypedSettingsStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

/**
 * One delete held through its undo window (Milestone R D4): what it is, and when it was asked for.
 *
 * Only the kind and the owner's id are kept, never a title or the thing itself: the file says what to delete, and the
 * kind's committer knows how.
 */
@Serializable
data class PendingDelete(
    /** The owner's id for the thing, as its feature passed it. */
    val id: String,
    /** The kind, matching a [PendingDeleteCommitter.kind]. */
    val kind: String,
    /** When it was scheduled, in epoch milliseconds; [PendingDeletes.settle] goes oldest first. */
    val scheduledAt: Long,
    /** How many commits have failed for it so far. */
    val attempts: Int = 0,
)

/**
 * The held deletes, as the file `settings/pending_deletes.json` keeps them (D2: pending deletes are preferences, not schema).
 */
@Serializable
data class PendingDeleteFile(
    val entries: List<PendingDelete> = emptyList(),
) {
    companion object {
        /** The settings file's name, as `SettingsStoreFactory.create` takes it. */
        const val STORE: String = "pending_deletes"

        val Default = PendingDeleteFile()
    }
}

/** [PendingDeleteStore] over the app's settings file. */
class SettingsPendingDeleteStore(
    private val file: TypedSettingsStore<PendingDeleteFile>,
) : PendingDeleteStore {
    override val entries: Flow<List<PendingDelete>> = file.flow.map { it.entries }

    override suspend fun read(): List<PendingDelete> = file.get().entries

    override suspend fun update(transform: (List<PendingDelete>) -> List<PendingDelete>) {
        file.update { current -> current.copy(entries = transform(current.entries)) }
    }
}

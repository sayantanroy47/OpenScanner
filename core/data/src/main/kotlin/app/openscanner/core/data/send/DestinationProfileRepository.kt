// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.send

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.DestinationProfileDao
import app.openscanner.core.database.DestinationProfileEntity
import app.openscanner.core.model.DestinationProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * The destination profiles' storage (M7 phase 7.1, FR-SND-008).
 *
 * A profile is a row, and only the row. The password it may carry is a vault secret that the sending feature writes and removes
 * alongside this repository, so this class never sees it and cannot leak it.
 */
class DestinationProfileRepository(
    private val dao: DestinationProfileDao,
    private val dispatchers: AppDispatchers,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    /** Every profile, in the order the person arranged them. */
    fun observeAll(): Flow<List<DestinationProfile>> = dao.observeAll().map { rows -> rows.map { it.toProfile() } }

    suspend fun all(): List<DestinationProfile> = withContext(dispatchers.io) { dao.all().map { it.toProfile() } }

    /** The profile with [id], or null when there is none (a rule or a queued send may name one that was deleted). */
    suspend fun get(id: Long): DestinationProfile? = withContext(dispatchers.io) { dao.byId(id)?.toProfile() }

    /**
     * Saves [profile]. A profile with id 0 is new: it gets the next id, the next position and the current time as its creation time.
     * An existing one keeps its position and creation time, so editing never moves it in the list.
     *
     * Returns the profile as stored.
     */
    suspend fun save(profile: DestinationProfile): DestinationProfile = withContext(dispatchers.io) {
        val existing = if (profile.id == 0L) null else dao.byId(profile.id)
        val row = DestinationProfileEntity(
            id = profile.id,
            name = profile.name.trim(),
            destinationId = profile.destinationId,
            subfolder = profile.subfolder?.trim()?.takeIf { it.isNotEmpty() },
            format = profile.format,
            namingTemplate = profile.namingTemplate?.trim()?.takeIf { it.isNotEmpty() },
            compressionPresetId = profile.compressionPresetId,
            hasPassword = profile.hasPassword,
            conflict = profile.conflict,
            position = existing?.position ?: (dao.maxPosition() + 1),
            createdAt = existing?.createdAt ?: clock(),
        )
        val id = dao.upsert(row)
        row.copy(id = if (row.id == 0L) id else row.id).toProfile()
    }

    /**
     * Puts back a deleted [profile] as it was: under its own id, at its stored position and with its stored creation time. [save]
     * would give it the end of the list and the current time, so an Undo would move it. Returns the profile as stored.
     */
    suspend fun restore(profile: DestinationProfile): DestinationProfile = withContext(dispatchers.io) {
        val row = DestinationProfileEntity(
            id = profile.id,
            name = profile.name,
            destinationId = profile.destinationId,
            subfolder = profile.subfolder,
            format = profile.format,
            namingTemplate = profile.namingTemplate,
            compressionPresetId = profile.compressionPresetId,
            hasPassword = profile.hasPassword,
            conflict = profile.conflict,
            position = profile.order,
            createdAt = profile.createdAt,
        )
        dao.upsert(row)
        row.toProfile()
    }

    /** Removes the profile with [id]. Returns true when there was one. */
    suspend fun delete(id: Long): Boolean = withContext(dispatchers.io) { dao.delete(id) > 0 }
}

internal fun DestinationProfileEntity.toProfile(): DestinationProfile = DestinationProfile(
    id = id,
    name = name,
    destinationId = destinationId,
    subfolder = subfolder,
    format = format,
    namingTemplate = namingTemplate,
    compressionPresetId = compressionPresetId,
    hasPassword = hasPassword,
    conflict = conflict,
    order = position,
    createdAt = createdAt,
)

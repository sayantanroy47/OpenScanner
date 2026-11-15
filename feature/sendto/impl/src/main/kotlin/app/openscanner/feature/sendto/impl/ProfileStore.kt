// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.data.send.DestinationProfileRepository
import app.openscanner.core.data.trash.TrashRepository
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.model.DestinationProfile
import app.openscanner.core.model.TrashItem
import app.openscanner.core.model.TrashKinds
import app.openscanner.core.security.SecretVault
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationPolicy
import app.openscanner.feature.sendto.api.UploadDestination
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What a profile's password does when the profile is saved (FR-SND-008). */
sealed interface PasswordChange {
    /** The password stays as it is. */
    data object Keep : PasswordChange

    /** The password is forgotten: the profile sends unprotected. */
    data object Clear : PasswordChange

    /** The password is replaced with [password], which the vault keeps. */
    data class Set(val password: String) : PasswordChange
}

/**
 * The destination profiles, as the sending feature uses them (M7 phase 7.1, FR-SND-008): the rows through [DestinationProfileRepository],
 * and the password through the [SecretVault], under the name `profile.<id>.password`. A password is never a column, so deleting a
 * profile removes its secret here, in the same place that writes it.
 */
@Inject
@SingleIn(AppScope::class)
class ProfileStore(
    private val repository: DestinationProfileRepository,
    private val vault: SecretVault,
) {
    /** Every profile, in the order the person arranged them. */
    fun observe(): Flow<List<DestinationProfile>> = repository.observeAll()

    suspend fun all(): List<DestinationProfile> = repository.all()

    /** The profile with [id], or null when it has been deleted. */
    suspend fun get(id: Long): DestinationProfile? = repository.get(id)

    /**
     * Saves [profile] with its password change. A new profile is saved first, so its id names its password. Returns the profile as stored.
     */
    suspend fun save(profile: DestinationProfile, password: PasswordChange): DestinationProfile = withContext(Dispatchers.IO) {
        val wanted = when (password) {
            PasswordChange.Keep -> profile
            PasswordChange.Clear -> profile.copy(hasPassword = false)
            is PasswordChange.Set -> profile.copy(hasPassword = true)
        }
        val saved = repository.save(wanted)
        try {
            when (password) {
                PasswordChange.Keep -> Unit
                PasswordChange.Clear -> vault.delete(passwordName(saved.id))
                is PasswordChange.Set -> vault.write(passwordName(saved.id), password.password)
            }
        } catch (failed: Exception) {
            // A new profile whose password could not be kept is taken back out: the editor shows the save as failed and the person saves
            // again, and that retry must not leave a second profile beside this one, with no password.
            if (profile.id == 0L) runCatching { repository.delete(saved.id) }
            throw failed
        }
        saved
    }

    /** Removes the profile and its password. Returns true when there was a profile to remove. */
    suspend fun delete(id: Long): Boolean = withContext(Dispatchers.IO) {
        val removed = repository.delete(id)
        vault.delete(passwordName(id))
        removed
    }

    /**
     * Deletes profile [id] to Trash (Milestone R, Y1 + Y2): its Trash row first, then the row here. The password stays in the
     * vault under the profile's id while the profile is in Trash (ids are never reused), so Put back brings back a profile that
     * still sends protected; Delete forever removes it. Returns the item for the snackbar's Undo, or null when there is no such
     * profile.
     */
    suspend fun deleteToTrash(id: Long, trash: TrashRepository): TrashItem? = withContext(Dispatchers.IO) {
        val profile = repository.get(id) ?: return@withContext null
        val item = trash.add(
            kind = TrashKinds.DESTINATION_PROFILE,
            ownerRef = id.toString(),
            title = profile.name,
            payload = trashJson.encodeToString(TrashedProfile.serializer(), TrashedProfile.of(profile)),
        )
        repository.delete(id)
        item
    }

    /** Put back: the profile returns under its own id, so rules and queued sends that name it find it again. */
    suspend fun putBack(item: TrashItem): Boolean = withContext(Dispatchers.IO) {
        val trashed = runCatching { trashJson.decodeFromString(TrashedProfile.serializer(), item.payload) }.getOrNull()
            ?: return@withContext false
        // Restore, not save: save would give the profile the end of the list and a new creation time, so an Undo would move it.
        if (repository.get(trashed.id) == null) repository.restore(trashed.toProfile())
        true
    }

    /** Delete forever: the profile's password leaves the vault. */
    suspend fun deleteForever(item: TrashItem) = withContext(Dispatchers.IO) {
        item.ownerRef.toLongOrNull()?.let { vault.delete(passwordName(it)) }
    }

    /** The password [profile] sends its PDFs with, or null when it has none or the vault can no longer open it. */
    suspend fun password(profile: DestinationProfile): String? = withContext(Dispatchers.IO) {
        if (profile.hasPassword) vault.read(passwordName(profile.id)) else null
    }

    /**
     * True when [profile] says it has a password but the vault holds none for it (X3-007, A11b-029). A backup carries the profile's
     * row but never its secret, so a restored profile arrives this way, and so does one whose vault key the system dropped. Such a
     * profile is not sent unprotected: the send stops with "password no longer available" (SendQueue) and the editor asks for the
     * password again.
     */
    suspend fun passwordLost(profile: DestinationProfile): Boolean = withContext(Dispatchers.IO) {
        profile.hasPassword && vault.read(passwordName(profile.id)) == null
    }

    /**
     * The destination a send to [destinationId] goes to: the profile's own destination for `profile:<id>`, and [destinationId] itself
     * otherwise. A profile that no longer exists resolves to its own id, which names no destination.
     */
    suspend fun destinationOf(destinationId: String): String {
        val profileId = DestinationIds.profileIdOf(destinationId) ?: return destinationId
        return repository.get(profileId)?.destinationId ?: destinationId
    }

    /** A profile as its Trash row keeps it: every column but the password, which stays in the vault. */
    @Serializable
    private data class TrashedProfile(
        val id: Long,
        val name: String,
        val destinationId: String,
        val subfolder: String?,
        val format: String,
        val namingTemplate: String?,
        val compressionPresetId: String?,
        val hasPassword: Boolean,
        val conflict: String,
        val order: Int,
        val createdAt: Long,
    ) {
        fun toProfile(): DestinationProfile = DestinationProfile(
            id = id,
            name = name,
            destinationId = destinationId,
            subfolder = subfolder,
            format = format,
            namingTemplate = namingTemplate,
            compressionPresetId = compressionPresetId,
            hasPassword = hasPassword,
            conflict = conflict,
            order = order,
            createdAt = createdAt,
        )

        companion object {
            fun of(profile: DestinationProfile): TrashedProfile = TrashedProfile(
                id = profile.id,
                name = profile.name,
                destinationId = profile.destinationId,
                subfolder = profile.subfolder,
                format = profile.format,
                namingTemplate = profile.namingTemplate,
                compressionPresetId = profile.compressionPresetId,
                hasPassword = profile.hasPassword,
                conflict = profile.conflict,
                order = profile.order,
                createdAt = profile.createdAt,
            )
        }
    }

    companion object {
        private val trashJson = Json { ignoreUnknownKeys = true }

        /** The vault name of profile [id]'s password. */
        fun passwordName(id: Long): String = "profile.$id.password"

        /** The conflict policy a profile chose, or [ConflictPolicy.KEEP_BOTH] for a name it does not know. */
        fun conflictOf(profile: DestinationProfile): ConflictPolicy =
            ConflictPolicy.entries.firstOrNull { it.name == profile.conflict } ?: ConflictPolicy.KEEP_BOTH

        /** The export format a profile writes, or PDF for a format it does not know. */
        fun formatOf(profile: DestinationProfile): ExportFormat = ExportFormat.fromId(profile.format)
    }
}

/**
 * The profiles the person can send to: those whose destination this build offers and the [policy] allows (FR-SND-008, D6). A profile
 * whose destination is not usable is hidden everywhere a send can be started, exactly like the destination itself.
 */
fun List<DestinationProfile>.usableWith(destinations: Set<UploadDestination>, policy: DestinationPolicy): List<DestinationProfile> {
    val usable = destinations.filter { it.isOffered() && policy.allows(it.id) }.map { it.id }.toSet()
    return filter { it.destinationId in usable }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import app.openscanner.core.data.send.DestinationProfileRepository
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.model.DestinationProfile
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
        when (password) {
            PasswordChange.Keep -> Unit
            PasswordChange.Clear -> vault.delete(passwordName(saved.id))
            is PasswordChange.Set -> vault.write(passwordName(saved.id), password.password)
        }
        saved
    }

    /** Removes the profile and its password. Returns true when there was a profile to remove. */
    suspend fun delete(id: Long): Boolean = withContext(Dispatchers.IO) {
        val removed = repository.delete(id)
        vault.delete(passwordName(id))
        removed
    }

    /** The password [profile] sends its PDFs with, or null when it has none or the vault can no longer open it. */
    suspend fun password(profile: DestinationProfile): String? = withContext(Dispatchers.IO) {
        if (profile.hasPassword) vault.read(passwordName(profile.id)) else null
    }

    /**
     * The destination a send to [destinationId] goes to: the profile's own destination for `profile:<id>`, and [destinationId] itself
     * otherwise. A profile that no longer exists resolves to its own id, which names no destination.
     */
    suspend fun destinationOf(destinationId: String): String {
        val profileId = DestinationIds.profileIdOf(destinationId) ?: return destinationId
        return repository.get(profileId)?.destinationId ?: destinationId
    }

    companion object {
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

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import app.openscanner.core.datastore.SettingsStoreFactory
import app.openscanner.core.datastore.TypedSettingsStore
import app.openscanner.core.security.SecretVault
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

/** How often a scheduled backup runs (FR-SND-013). */
enum class BackupSchedule(val days: Long) {
    OFF(0),
    DAILY(1),
    WEEKLY(7),
}

/**
 * The backup's settings, in `settings/backup.json` (FR-SND-013).
 *
 * The scheduled backup's passphrase is not here: it is in the [SecretVault] under [BackupStore.PASSPHRASE_KEY]. The last result
 * is here so Settings can show it after the worker that made it is gone.
 */
@Serializable
data class BackupSettings(
    /** A [BackupSchedule] name. */
    val schedule: String = BackupSchedule.OFF.name,
    /** The folder scheduled backups go to, as a persisted SAF tree URI; used when [destinationId] is null. */
    val folderUri: String? = null,
    /** An upload destination's id (or a profile's) that scheduled backups go to instead of a folder. */
    val destinationId: String? = null,
    /** When the last backup finished, in epoch milliseconds, whether it worked or not. */
    val lastAt: Long? = null,
    /** Whether the last backup worked. */
    val lastOk: Boolean? = null,
    /** Why the last backup failed, as a reason key ([BackupReasons]), or null when it worked. */
    val lastReason: String? = null,
    /** The last good backup's size in bytes and its document count, for the Settings row. */
    val lastBytes: Long? = null,
    val lastDocuments: Long? = null,
    /**
     * A scheduled backup that was built and is part way to a cloud destination: the file in the cache, its SHA-256 and the
     * destination's resume token. A retry sends the same file, so a resumable upload continues rather than starts again.
     */
    val pendingFile: String? = null,
    val pendingHash: String? = null,
    val pendingResume: String? = null,
    /**
     * The id of the passphrase the pending file was encrypted with ([BackupStore.passphraseId]). A file made under another
     * passphrase
     * is never sent again: the newest backup in the cloud would open only with a passphrase the person may have forgotten.
     */
    val pendingPassphraseId: String? = null,
    /**
     * The document a backup started from the screen is being written to, until it is saved or removed (R12b-012). A process killed
     * mid-write leaves it set, and the next backup removes that unfinished file before it starts.
     */
    val writingUri: String? = null,
) {
    val scheduleValue: BackupSchedule get() = BackupSchedule.entries.firstOrNull { it.name == schedule } ?: BackupSchedule.OFF

    companion object {
        val Default = BackupSettings()
    }
}

/** The reason keys a backup records when it fails; Settings and the notification turn each into words. */
object BackupReasons {
    const val NO_PASSPHRASE = "no_passphrase"
    const val NO_TARGET = "no_target"
    const val FOLDER_LOST = "folder_lost"
    const val NO_SPACE = "no_space"
    const val WRITE_FAILED = "write_failed"
    const val NOT_ALLOWED = "not_allowed"
    const val DESTINATION_GONE = "destination_gone"
    const val SIGN_IN = "sign_in"
    const val UPLOAD_FAILED = "upload_failed"
    const val GAVE_UP = "gave_up"
    const val LIBRARY_CHANGED = "library_changed"
}

/** The backup's settings and its passphrase, in one place (FR-SND-013). */
@SingleIn(AppScope::class)
@Inject
class BackupStore(
    factory: SettingsStoreFactory,
    private val vault: SecretVault,
) {
    val settings: TypedSettingsStore<BackupSettings> = factory.create(STORE, BackupSettings.serializer(), BackupSettings.Default)

    /** The scheduled backups' passphrase, or null when none is set (or the Keystore key is gone, which reads the same). */
    fun passphrase(): String? = vault.read(PASSPHRASE_KEY)

    /** An id that changes with every passphrase set, so a file made under an earlier one is told apart. Null when none. */
    fun passphraseId(): String? = vault.read(PASSPHRASE_ID_KEY)

    /**
     * Sets the passphrase, with a new id. The id is written first: if the two writes are cut between, the id no longer matches the
     * passphrase, so a pending file made under the old one is discarded rather than sent. Written the other way round, a file made
     * under the old passphrase would still match the id and be uploaded, where the cloud copy opens only with the old passphrase.
     */
    fun setPassphrase(passphrase: String) {
        vault.write(PASSPHRASE_ID_KEY, UUID.randomUUID().toString())
        vault.write(PASSPHRASE_KEY, passphrase)
    }

    fun clearPassphrase() {
        vault.delete(PASSPHRASE_KEY)
        vault.delete(PASSPHRASE_ID_KEY)
    }

    /** Forgets the file a scheduled cloud backup was part way to sending, and the record of it. */
    suspend fun clearPending() {
        settings.get().pendingFile?.let { File(it).delete() }
        settings.update { it.copy(pendingFile = null, pendingHash = null, pendingResume = null, pendingPassphraseId = null) }
    }

    suspend fun recordSuccess(at: Long, bytes: Long, documents: Long) = settings.update {
        it.copy(lastAt = at, lastOk = true, lastReason = null, lastBytes = bytes, lastDocuments = documents)
    }

    suspend fun recordFailure(at: Long, reason: String) = settings.update { it.copy(lastAt = at, lastOk = false, lastReason = reason) }

    companion object {
        const val STORE = "backup"
        const val PASSPHRASE_KEY = "backup.passphrase"
        const val PASSPHRASE_ID_KEY = "backup.passphrase.id"
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.content.Context
import androidx.core.net.toUri
import app.openscanner.core.common.sha256Hex
import app.openscanner.feature.sendto.api.ConflictPolicy
import app.openscanner.feature.sendto.api.DestinationConnection
import app.openscanner.feature.sendto.api.DestinationIds
import app.openscanner.feature.sendto.api.DestinationPolicy
import app.openscanner.feature.sendto.api.UploadDestination
import app.openscanner.feature.sendto.api.UploadRequest
import app.openscanner.feature.sendto.api.UploadResult
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException

/** What one scheduled run came to, which the worker turns into WorkManager's answer and, on a failure, a notification. */
sealed interface BackupRun {
    /** A backup was made and is where it should be. */
    data object Done : BackupRun

    /** Nothing to do: scheduling is off. */
    data object Skipped : BackupRun

    /** Try again under WorkManager's backoff: the destination asked for it, or the upload stopped part way. */
    data object Retry : BackupRun

    /** It cannot work until the person changes something. [reason] is a [BackupReasons] key. */
    data class Failed(val reason: String) : BackupRun
}

/**
 * A scheduled backup (FR-SND-013): one run, to the folder or the upload destination the person chose.
 *
 * A folder gets the backup written straight into a new file, and then keeps only the newest [BackupRetention.KEEP] backups. An
 * upload destination gets a file built in the cache and sent with [UploadDestination.upload] directly, under `Backups`, never
 * replacing an older backup. Its answers are handled as the upload queue handles them: a retry waits, a partial upload keeps
 * its file and resume token for the next attempt, a lost sign-in or a refusal ends the run and says why.
 */
@SingleIn(AppScope::class)
@Inject
class ScheduledBackup(
    private val context: Context,
    private val store: BackupStore,
    private val maker: BackupMaker,
    private val destinations: Set<UploadDestination>,
    private val policy: DestinationPolicy,
) {
    /** The name an upload destination shows for itself, for the notification; its id when this build does not have it. */
    fun labelFor(destinationId: String?): String? =
        destinationId?.let { id -> destinations.firstOrNull { it.id == id }?.label(context) ?: id }

    /** Runs once. [attempt] is WorkManager's count of earlier attempts of this period's run. */
    suspend fun run(attempt: Int, progress: (done: Long, total: Long) -> Unit = { _, _ -> }): BackupRun {
        val current = store.settings.get()
        if (current.scheduleValue == BackupSchedule.OFF) return BackupRun.Skipped
        val passphrase = store.passphrase() ?: return fail(BackupReasons.NO_PASSPHRASE)
        val passphraseId = store.passphraseId() ?: return fail(BackupReasons.NO_PASSPHRASE)
        val destinationId = current.destinationId
        return try {
            if (destinationId == null) {
                val folder = current.folderUri ?: return fail(BackupReasons.NO_TARGET)
                toFolder(SafBackupFolder(context.contentResolver, folder.toUri()), passphrase, progress)
            } else {
                toDestination(destinationId, passphrase, passphraseId, current, attempt, progress)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: BackupException) {
            when {
                // The library changed while it was read (R12b-011): a later try makes a whole backup, so it is tried again under the
                // backoff, and named only once the tries are spent.
                failure.error == BackupError.LIBRARY_CHANGED && attempt + 1 < MAX_ATTEMPTS -> BackupRun.Retry

                failure.error == BackupError.LIBRARY_CHANGED -> fail(BackupReasons.LIBRARY_CHANGED)

                failure.error == BackupError.NO_SPACE -> fail(BackupReasons.NO_SPACE)

                else -> fail(BackupReasons.WRITE_FAILED)
            }
        } catch (_: SecurityException) {
            fail(BackupReasons.FOLDER_LOST)
        } catch (_: IOException) {
            fail(BackupReasons.WRITE_FAILED)
        } catch (unexpected: Exception) {
            // Not a case this run knows. It is recorded, so Settings does not keep showing the last good backup as the newest state,
            // and the exception goes on to the worker, which retries it under the backoff.
            store.recordFailure(System.currentTimeMillis(), BackupReasons.WRITE_FAILED)
            throw unexpected
        }
    }

    private suspend fun toFolder(folder: BackupFolder, passphrase: String, progress: (Long, Long) -> Unit): BackupRun {
        if (!folder.isWritable()) return fail(BackupReasons.FOLDER_LOST)
        // A backup this app was writing when its process was killed is not a backup: it was written under a partial name, and it goes
        // now (R12b-012). Only the app's own partial names are touched.
        folder.list().filter { BackupRetention.isPartialName(it.name) }.forEach { folder.delete(it.id) }
        val now = System.currentTimeMillis()
        val finalName = BackupRetention.fileName(now)
        // Written under a name that is not a backup's, and renamed once the file is whole and checked, so a killed write never leaves
        // a file that looks like a backup. A provider that cannot rename gets the final name from the start, as before: a killed
        // write there leaves a file the restore reports as incomplete.
        var (id, output) = folder.create(BackupRetention.partialName(finalName)) ?: return fail(BackupReasons.WRITE_FAILED)
        val renamable = folder.supportsRename(id)
        if (!renamable) {
            runCatching { output.close() }
            folder.delete(id)
            val plain = folder.create(finalName) ?: return fail(BackupReasons.WRITE_FAILED)
            id = plain.first
            output = plain.second
        }
        val manifest = try {
            maker.write(output, passphrase.toCharArray(), progress)
        } catch (failure: Throwable) {
            // A half-written backup is worse than none: it looks like one and does not open.
            folder.delete(id)
            throw failure
        }
        // The new file is read back, every byte against its manifest, before any older backup is deleted. A provider that stored it
        // short would otherwise leave one backup fewer and none good in its place (A11b-018). A file that does not check is removed.
        try {
            val stored = folder.open(id) ?: throw BackupException(BackupError.VERIFY_FAILED)
            val checked = maker.verify(stored, passphrase.toCharArray())
            if (checked.entries != manifest.entries || checked.createdAt != manifest.createdAt) {
                throw BackupException(BackupError.VERIFY_FAILED)
            }
        } catch (failure: Throwable) {
            folder.delete(id)
            throw failure
        }
        if (renamable) {
            // Refused after all: the checked backup keeps a partial name, which the next run would delete, so it is not counted as made.
            id = folder.rename(id, finalName) ?: run {
                folder.delete(id)
                return fail(BackupReasons.WRITE_FAILED)
            }
        }
        BackupRetention.toDelete(folder.list()).forEach { folder.delete(it.id) }
        store.recordSuccess(System.currentTimeMillis(), manifest.totalBytes, manifest.documents)
        return BackupRun.Done
    }

    private suspend fun toDestination(
        destinationId: String,
        passphrase: String,
        passphraseId: String,
        current: BackupSettings,
        attempt: Int,
        progress: (Long, Long) -> Unit,
    ): BackupRun {
        if (!policy.allows(destinationId)) return fail(BackupReasons.NOT_ALLOWED, clearPending = true)
        val destination = destinations.firstOrNull { it.id == destinationId && it.id != DestinationIds.FOLDER && it.isOffered() }
            ?: return fail(BackupReasons.DESTINATION_GONE, clearPending = true)
        when (destination.connection()) {
            DestinationConnection.NotConnected, DestinationConnection.SignInAgain -> return fail(BackupReasons.SIGN_IN, clearPending = true)
            else -> Unit
        }

        // An upload that stopped part way sends the same file again, so its resume token still means something. A file made under
        // another passphrase is never sent: the cloud copy would open only with a passphrase the person may have forgotten. A file
        // older than a day is built again, so the newest copy in the cloud is not named for a days-old snapshot (A11b-020).
        val kept = current.pendingFile?.let(::File)?.takeIf {
            it.isFile && current.pendingHash != null && current.pendingPassphraseId == passphraseId &&
                PendingBackup.isFresh(it.lastModified(), System.currentTimeMillis())
        }
        if (current.pendingFile != null && kept == null) clearPending()
        val file: File
        val hash: String
        val resume: String?
        var documents = current.lastDocuments ?: 0L
        if (kept != null && current.pendingHash != null) {
            file = kept
            hash = current.pendingHash
            resume = current.pendingResume
        } else {
            if (!maker.hasRoomForUpload()) return fail(BackupReasons.NO_SPACE)
            file = maker.uploadFile(BackupRetention.fileName(System.currentTimeMillis()))
            file.parentFile?.mkdirs()
            val manifest = try {
                maker.write(file.outputStream(), passphrase.toCharArray(), progress)
            } catch (failure: Throwable) {
                file.delete()
                throw failure
            }
            documents = manifest.documents
            hash = file.sha256Hex()
            resume = null
            store.settings.update {
                it.copy(pendingFile = file.path, pendingHash = hash, pendingResume = null, pendingPassphraseId = passphraseId)
            }
        }

        val request = UploadRequest(
            file = file,
            displayName = file.name,
            mimeType = SafBackupFolder.MIME,
            contentHash = hash,
            resumeToken = resume,
            subfolder = SUBFOLDER,
            conflict = ConflictPolicy.KEEP_BOTH,
            documentId = null,
            onProgress = { sent -> progress(sent, file.length()) },
        )
        return when (val result = destination.upload(request)) {
            is UploadResult.Stored -> {
                val size = file.length()
                clearPending()
                store.recordSuccess(System.currentTimeMillis(), size, documents)
                BackupRun.Done
            }

            is UploadResult.Partial -> {
                store.settings.update { it.copy(pendingResume = result.resumeToken) }
                BackupRun.Retry
            }

            is UploadResult.Retry -> {
                if (attempt + 1 >= MAX_ATTEMPTS) fail(BackupReasons.GAVE_UP, clearPending = true) else BackupRun.Retry
            }

            is UploadResult.NeedsSignIn -> {
                fail(BackupReasons.SIGN_IN, clearPending = true)
            }

            is UploadResult.Failed -> {
                fail(BackupReasons.UPLOAD_FAILED, clearPending = true)
            }
        }
    }

    private suspend fun fail(reason: String, clearPending: Boolean = false): BackupRun {
        if (clearPending) clearPending()
        store.recordFailure(System.currentTimeMillis(), reason)
        return BackupRun.Failed(reason)
    }

    private suspend fun clearPending() = store.clearPending()

    companion object {
        /** The folder under the destination's root that backups go to. */
        const val SUBFOLDER = "Backups"

        /** The queue's own cap (`SendQueue.MAX_ATTEMPTS`): after this many attempts the run is failed and the next period tries anew. */
        const val MAX_ATTEMPTS = 8
    }
}

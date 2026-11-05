// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the backup or restore screen is. */
sealed interface BackupStage {
    /** Backing up: the passphrase, typed twice, then the place to save. */
    data object Ready : BackupStage

    /** Restoring: no file chosen yet, or one chosen and waiting for its passphrase. */
    data class Choose(val file: Uri?) : BackupStage

    /** Working. [percent] is null until the size is known. */
    data class Working(val restoring: Boolean, val percent: Int?) : BackupStage

    /** A backup was saved. */
    data class Saved(val documents: Long, val bytes: Long) : BackupStage

    /**
     * A backup is staged and checked: what it holds, waiting for the person's confirmation. [removedHere] is how many documents on
     * this phone the restore would remove (A11a-010), or null when that could not be counted.
     */
    data class Preview(val manifest: BackupManifest, val removedHere: Long? = null) : BackupStage

    /** Confirmed; the app is restarting into the restored library. */
    data object Restarting : BackupStage

    /** It did not work. [error] is null for a failure that is not the backup's (the file could not be opened or written). */
    data class Failed(val restoring: Boolean, val error: BackupError?) : BackupStage
}

/**
 * The backup and restore screen's state (FR-SND-013).
 *
 * The passphrase is passed in when it is used and is never kept here, written anywhere or logged; the screen holds it only while
 * the field is on screen. A backup being written when the person leaves is stopped and its half-written file deleted.
 */
@ViewModelKey
@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
class BackupViewModel(
    private val context: Context,
    private val maker: BackupMaker,
) : ViewModel() {
    private val _stage = MutableStateFlow<BackupStage>(BackupStage.Ready)
    val stage: StateFlow<BackupStage> = _stage.asStateFlow()

    /** Puts the screen in restore mode, once, when it opens as the restore screen. */
    fun startRestore() {
        if (_stage.value == BackupStage.Ready) _stage.value = BackupStage.Choose(file = null)
    }

    /** The backup being written, kept so [stopBackup] can cancel it. */
    private var writing: Job? = null

    /** Writes a backup to [target], a document the person just created. */
    fun backUp(target: Uri, passphrase: String) {
        if (PassphraseStrength.of(passphrase) == PassphraseStrength.TOO_SHORT) return
        _stage.value = BackupStage.Working(restoring = false, percent = null)
        writing = viewModelScope.launchSafely("BackupViewModel.backUp") {
            try {
                val output = context.contentResolver.openOutputStream(target, "wt")
                    ?: throw java.io.IOException("The provider would not open the file")
                var shown = -1
                val manifest = maker.write(output, passphrase.toCharArray()) { done, total ->
                    val percent = percentOf(done, total)
                    if (percent != shown) {
                        shown = percent
                        _stage.value = BackupStage.Working(restoring = false, percent = percent)
                    }
                }
                // Read back, and every byte checked against the manifest, before the backup counts as saved: a provider that stored the
                // file short would otherwise say "saved" for a backup that will not open. A scheduled backup is checked the same way.
                _stage.value = BackupStage.Working(restoring = false, percent = null)
                val stored = context.contentResolver.openInputStream(target)
                    ?: throw java.io.IOException("The provider would not open the file")
                val checked = maker.verify(stored, passphrase.toCharArray())
                if (checked.entries != manifest.entries || checked.createdAt != manifest.createdAt) {
                    throw BackupException(BackupError.VERIFY_FAILED)
                }
                _stage.value = BackupStage.Saved(manifest.documents, manifest.totalBytes)
            } catch (cancelled: CancellationException) {
                // Stopped, by the person or by leaving the screen: the partial file goes, and the form comes back.
                deleteDocument(target)
                _stage.value = BackupStage.Ready
                throw cancelled
            } catch (failure: BackupException) {
                deleteDocument(target)
                _stage.value = BackupStage.Failed(restoring = false, error = failure.error)
            } catch (_: Exception) {
                deleteDocument(target)
                _stage.value = BackupStage.Failed(restoring = false, error = null)
            }
        }
    }

    /** Stops the backup being written (A11b-021). The half-written file is deleted; nothing is kept. */
    fun stopBackup() {
        writing?.cancel()
    }

    /** The person chose a backup file to restore. */
    fun chooseFile(file: Uri) {
        _stage.value = BackupStage.Choose(file)
    }

    /** Decrypts and checks the chosen file into the staging directory, then shows what it holds. */
    fun open(passphrase: String) {
        val file = (_stage.value as? BackupStage.Choose)?.file ?: return
        if (passphrase.isEmpty()) return
        _stage.value = BackupStage.Working(restoring = true, percent = null)
        viewModelScope.launchSafely("BackupViewModel.open") {
            try {
                val size = sizeOf(file)
                val input = context.contentResolver.openInputStream(file)
                    ?: throw java.io.IOException("The provider would not open the file")
                var shown = -1
                val manifest = maker.stage(input, size, passphrase.toCharArray()) { done ->
                    val percent = if (size != null) percentOf(done, size) else null
                    if (percent != null && percent != shown) {
                        shown = percent
                        _stage.value = BackupStage.Working(restoring = true, percent = percent)
                    }
                }
                _stage.value = BackupStage.Preview(manifest, removedHere = maker.documentsRemovedByStaged())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: BackupException) {
                _stage.value = BackupStage.Failed(restoring = true, error = failure.error)
            } catch (_: Exception) {
                _stage.value = BackupStage.Failed(restoring = true, error = null)
            }
        }
    }

    /** The person confirmed: the staged library replaces this one at the restart that follows. */
    fun confirmRestore() {
        if (_stage.value !is BackupStage.Preview) return
        _stage.value = BackupStage.Restarting
        viewModelScope.launchSafely("BackupViewModel.confirmRestore") {
            try {
                maker.confirmRestore()
                AppRestart.restart(context)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _stage.value = BackupStage.Failed(restoring = true, error = null)
            }
        }
    }

    /** Back to the start of the flow, dropping anything staged. */
    fun reset(restoring: Boolean) {
        viewModelScope.launchSafely("BackupViewModel.reset") { runCatching { maker.discardRestore() } }
        _stage.value = if (restoring) BackupStage.Choose(file = null) else BackupStage.Ready
    }

    override fun onCleared() {
        // A restore that was opened but not confirmed leaves nothing behind. The staged library can be gigabytes, so it is
        // deleted on a background thread, not the main one; this view model's own scope is already cancelled here. A restore
        // still being staged is deleted too: its cancellation also deletes it, but only once the read notices, and a stop
        // just after the read has finished would otherwise leave the decrypted library in place.
        val stage = _stage.value
        if (stage is BackupStage.Preview || (stage is BackupStage.Working && stage.restoring)) {
            val swap = PendingRestore.swapFor(context)
            thread(name = "discard-staged-restore") { runCatching { swap.discardStaging() } }
        }
    }

    private fun deleteDocument(target: Uri) {
        // A provider's delete can take a while for a large file, so it is not made on the main thread the screen draws on.
        thread(name = "discard-backup-file") { runCatching { DocumentsContract.deleteDocument(context.contentResolver, target) } }
    }

    private fun sizeOf(file: Uri): Long? =
        context.contentResolver.query(file, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }

    private fun percentOf(done: Long, total: Long): Int =
        if (total <= 0) 0 else (done * PERCENT / total).toInt().coerceIn(0, PERCENT)

    private companion object {
        const val PERCENT = 100
    }
}

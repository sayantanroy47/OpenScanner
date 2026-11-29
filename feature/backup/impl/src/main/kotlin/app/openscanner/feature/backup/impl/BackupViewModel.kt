// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.openscanner.core.common.launchSafely
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import kotlin.concurrent.thread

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
// Its Context is the Application (AppGraph.applicationContext), which outlives every view model: nothing leaks.
@SuppressLint("StaticFieldLeak")
class BackupViewModel(
    private val context: Context,
    private val maker: BackupMaker,
    private val store: BackupStore,
) : ViewModel() {
    private val _stage = MutableStateFlow<BackupStage>(BackupStage.Ready)
    val stage: StateFlow<BackupStage> = _stage.asStateFlow()

    /** Opens [uri] for writing over what it holds. The caller owns the stream and closes it (each caller does, with `use`). */
    private fun outputOf(uri: Uri): OutputStream? = context.contentResolver.openOutputStream(uri, "wt")

    /** Opens [uri] for reading. The caller owns the stream and closes it (each caller does, with `use`). */
    private fun inputOf(uri: Uri): InputStream? = context.contentResolver.openInputStream(uri)

    /** Puts the screen in restore mode, once, when it opens as the restore screen. */
    fun startRestore() {
        if (_stage.value == BackupStage.Ready) _stage.value = BackupStage.Choose(file = null)
    }

    /** The backup being written, kept so [stopBackup] can cancel it. */
    private var writing: Job? = null

    /** The restore being read and checked, kept so [stopBackup] can cancel it too (the restore screen shows the same Stop). */
    private var reading: Job? = null

    /** Writes a backup to [target], a document the person just created. */
    fun backUp(target: Uri, passphrase: String) {
        if (PassphraseStrength.of(passphrase) == PassphraseStrength.TOO_SHORT) return
        _stage.value = BackupStage.Working(restoring = false, percent = null)
        writing = viewModelScope.launchSafely("BackupViewModel.backUp") {
            // The document the bytes go to: the one chosen, or the same one under a partial name while it is written (R12b-012).
            var work = target
            try {
                // Provider calls can block for a cloud file, so they are not made on the main thread the screen draws on.
                val finalName = withContext(Dispatchers.IO) {
                    removeUnfinished()
                    // Kept, so the file can still be removed by the next backup when this process is killed before it is done.
                    runCatching { context.contentResolver.takePersistableUriPermission(target, GRANT) }
                    displayName(target)
                }
                // Written under a name that is not a backup's, and given its name back once it is whole and checked, so a killed write
                // never leaves a file that looks like a backup. A provider that cannot rename keeps the chosen name from the start; the
                // record below still lets the next backup remove what a killed write left.
                val partial = withContext(Dispatchers.IO) {
                    if (finalName == null || !supportsRename(target)) {
                        null
                    } else {
                        runCatching {
                            DocumentsContract.renameDocument(context.contentResolver, target, BackupRetention.partialName(finalName))
                        }.getOrNull()
                    }
                }
                if (partial != null) work = partial
                activeWriting = work.toString()
                store.settings.update { it.copy(writingUri = work.toString()) }
                val destination = work
                val output = withContext(Dispatchers.IO) { outputOf(destination) }
                    ?: throw java.io.IOException("The provider would not open the file")
                var shown = -1
                // `write` closes the stream itself; `use` only makes that visible here, and closing twice is harmless.
                val manifest = output.use { stream ->
                    maker.write(stream, passphrase.toCharArray()) { done, total ->
                        val percent = percentOf(done, total)
                        if (percent != shown) {
                            shown = percent
                            _stage.value = BackupStage.Working(restoring = false, percent = percent)
                        }
                    }
                }
                // Read back, and every byte checked against the manifest, before the backup counts as saved: a provider that stored the
                // file short would otherwise say "saved" for a backup that will not open. A scheduled backup is checked the same way.
                _stage.value = BackupStage.Working(restoring = false, percent = null)
                val stored = withContext(Dispatchers.IO) { inputOf(destination) }
                    ?: throw java.io.IOException("The provider would not open the file")
                val checked = stored.use { maker.verify(it, passphrase.toCharArray()) }
                if (checked.entries != manifest.entries || checked.createdAt != manifest.createdAt) {
                    throw BackupException(BackupError.VERIFY_FAILED)
                }
                if (partial != null && finalName != null) {
                    // A provider that took the first rename and refuses this one leaves a checked file under a partial name: it is not
                    // called saved, because it does not look like a backup and the next backup would remove it.
                    work = withContext(Dispatchers.IO) {
                        runCatching { DocumentsContract.renameDocument(context.contentResolver, destination, finalName) }.getOrNull()
                    } ?: throw java.io.IOException("The provider would not give the backup its name")
                }
                withContext(NonCancellable) { finishWriting(work, delete = false) }
                _stage.value = BackupStage.Saved(manifest.documents, manifest.totalBytes)
            } catch (cancelled: CancellationException) {
                // Stopped, by the person or by leaving the screen: the partial file goes, and the form comes back.
                withContext(NonCancellable) { finishWriting(work, delete = true) }
                _stage.value = BackupStage.Ready
                throw cancelled
            } catch (failure: BackupException) {
                withContext(NonCancellable) { finishWriting(work, delete = true) }
                _stage.value = BackupStage.Failed(restoring = false, error = failure.error)
            } catch (_: Exception) {
                withContext(NonCancellable) { finishWriting(work, delete = true) }
                _stage.value = BackupStage.Failed(restoring = false, error = null)
            }
        }
    }

    /**
     * Ends the record of the file being written: deletes it when [delete], gives back the grant taken for it, and clears
     * [BackupSettings.writingUri]. Provider calls run off the main thread.
     */
    private suspend fun finishWriting(work: Uri, delete: Boolean) {
        withContext(Dispatchers.IO) {
            if (delete) runCatching { DocumentsContract.deleteDocument(context.contentResolver, work) }
            runCatching { context.contentResolver.releasePersistableUriPermission(work, GRANT) }
        }
        if (activeWriting == work.toString()) activeWriting = null
        runCatching { store.settings.update { if (it.writingUri == work.toString()) it.copy(writingUri = null) else it } }
    }

    /**
     * Removes the file a backup from this screen was writing when its process was killed (R12b-012), named in
     * [BackupSettings.writingUri]. One this process is writing now is left alone. Blocks: call it on the I/O dispatcher.
     */
    private suspend fun removeUnfinished() {
        val left = store.settings.get().writingUri ?: return
        if (left == activeWriting) return
        val uri = left.toUri()
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
        runCatching { context.contentResolver.releasePersistableUriPermission(uri, GRANT) }
        store.settings.update { if (it.writingUri == left) it.copy(writingUri = null) else it }
    }

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
        }
    }.getOrNull()

    private fun supportsRename(uri: Uri): Boolean = runCatching {
        context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use { cursor ->
            cursor.moveToFirst() && !cursor.isNull(0) &&
                (cursor.getInt(0) and DocumentsContract.Document.FLAG_SUPPORTS_RENAME) != 0
        } ?: false
    }.getOrDefault(false)

    /**
     * Stops the backup being written (A11b-021), or the restore being checked. A backup's half-written file is deleted; a restore's
     * staged copy is deleted, and the library is not touched.
     */
    fun stopBackup() {
        writing?.cancel()
        reading?.cancel()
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
        reading = viewModelScope.launchSafely("BackupViewModel.open") {
            try {
                val size = withContext(Dispatchers.IO) { sizeOf(file) }
                val input = withContext(Dispatchers.IO) { inputOf(file) }
                    ?: throw java.io.IOException("The provider would not open the file")
                var shown = -1
                val manifest = input.use { stream ->
                    maker.stage(stream, size, passphrase.toCharArray()) { done ->
                        val percent = if (size != null) percentOf(done, size) else null
                        if (percent != null && percent != shown) {
                            shown = percent
                            _stage.value = BackupStage.Working(restoring = true, percent = percent)
                        }
                    }
                }
                _stage.value = BackupStage.Preview(manifest, removedHere = maker.documentsRemovedByStaged())
            } catch (cancelled: CancellationException) {
                // Stopped by the person: the staged copy is already gone (BackupMaker.stage), and the form comes back to choose again.
                _stage.value = BackupStage.Choose(file)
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

    private fun sizeOf(file: Uri): Long? =
        context.contentResolver.query(file, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }

    private fun percentOf(done: Long, total: Long): Int =
        if (total <= 0) 0 else (done * PERCENT / total).toInt().coerceIn(0, PERCENT)

    private companion object {
        const val PERCENT = 100
        const val GRANT = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION

        /** The document this process is writing a backup to, so a second screen does not remove it as unfinished. */
        @Volatile
        var activeWriting: String? = null
    }
}

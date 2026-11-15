// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.backup.impl

import android.content.Context
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.database.OpenScannerDatabase
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Makes a backup and stages a restore (FR-SND-013): the steps around [BackupArchive] that need the phone.
 *
 * Backing up takes a `VACUUM INTO` snapshot of the database into the cache, streams it and the library through the cipher into
 * the output, and deletes the snapshot. Restoring checks the free space, decrypts and verifies into the staging directory, has
 * SQLite check the staged database and rebases its file paths, and leaves the swap to [PendingRestore] at the next start.
 */
@SingleIn(AppScope::class)
@Inject
class BackupMaker(
    private val context: Context,
    private val source: LibrarySource,
    private val dispatchers: AppDispatchers,
) {
    /** This phone's sealed contents, opened only when a backup has a sealed row to carry (R12b-010). */
    private val sealed: SealedContent by lazy { KeystoreSealedContent(context) }

    /** Held while a backup is written: there is one snapshot file, and two backups at once would share it. */
    private val writing = Mutex()

    /** The bytes a backup reads: the live database and the library files. The snapshot and an upload's file need about as much. */
    suspend fun librarySize(): Long = withContext(dispatchers.io) {
        BackupArchive.sizeOf(context.getDatabasePath(OpenScannerDatabase.NAME), source.filesRoot)
    }

    /**
     * Writes a backup of the whole library into [out], and closes it.
     *
     * @param onProgress the bytes read so far and the total.
     * @throws BackupException [BackupError.NO_SPACE] when the cache cannot hold the database snapshot.
     */
    suspend fun write(
        out: OutputStream,
        passphrase: CharArray,
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
    ): BackupManifest = try {
        writing.withLock { writeAlone(out, passphrase, onProgress) }
    } catch (failure: Throwable) {
        // Stopped, or failed before the archive took [out] over (a snapshot that did not copy, a stopped wait for another backup):
        // [out] is closed here as the contract says, so a provider's file is not left open. Closing twice is harmless.
        runCatching { out.close() }
        throw failure
    }

    /**
     * [write], with the snapshot to itself: [writing] is held, so a scheduled backup and one the person started cannot both use
     * the one snapshot file, where each deleted the other's copy of the database.
     */
    private suspend fun writeAlone(
        out: OutputStream,
        passphrase: CharArray,
        onProgress: (done: Long, total: Long) -> Unit,
    ): BackupManifest = withContext(dispatchers.io) {
        val job = coroutineContext.job
        val workDir = File(context.cacheDir, WORK_DIR).apply { mkdirs() }
        val live = context.getDatabasePath(OpenScannerDatabase.NAME)
        if (workDir.usableSpace < live.length() + File(live.path + "-wal").length() + SPACE_MARGIN) {
            out.close()
            throw BackupException(BackupError.NO_SPACE)
        }
        val snapshot = File(workDir, "snapshot.db")
        try {
            source.copyDatabase(snapshot)
            // The barcode history and the signature pictures travel opened inside the sealed archive (R12b-010). When this phone's
            // key cannot open them, the rows go, as before, and the manifest says those parts are not in the backup.
            val opened = try {
                openSealed(snapshot)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                StagedDatabase.emptySealedRows(snapshot)
                null
            }
            // The paths the snapshot names, so a page deleted while the backup streams fails it instead of being left out (R12b-011).
            val referenced = StagedDatabase.referencedPaths(snapshot, source.filesRoot.absolutePath)
            val settings = BackupArchive.settingsFiles(source.filesRoot)
            val parts = buildList {
                add(BackupArchive.PART_SETTINGS)
                if (opened != null) {
                    add(BackupArchive.PART_SIGNATURES)
                    add(BackupArchive.PART_BARCODES)
                }
            }
            val counts = source.counts()
            val (versionName, versionCode) = source.appVersion()
            val meta = BackupMeta(
                schemaVersion = source.schemaVersion,
                appVersionName = versionName,
                appVersionCode = versionCode,
                createdAt = System.currentTimeMillis(),
                documents = counts.documents,
                pages = counts.pages,
            )
            BackupArchive.write(
                out,
                passphrase,
                snapshot,
                source.filesRoot,
                meta,
                settings = settings,
                pictures = opened.orEmpty(),
                referenced = referenced,
                parts = parts,
                onProgress = onProgress,
                checkCancelled = { job.ensureActive() },
            )
        } finally {
            snapshot.delete()
        }
    }

    /**
     * Opens the snapshot's sealed rows for the archive (R12b-010): each barcode row's text in the clear, a row that does not open
     * removed, and each signature picture read from the secret store, an entry whose picture cannot be read removed. Returns the
     * pictures by their archive entry.
     */
    private suspend fun openSealed(snapshot: File): Map<String, ByteArray> {
        val barcodes = StagedDatabase.barcodeRows(snapshot).associate { (id, text) -> id to sealed.openBarcode(text, id) }
        val pictures = LinkedHashMap<String, ByteArray>()
        val without = ArrayList<String>()
        for (id in StagedDatabase.signatureAssetIds(snapshot)) {
            val png = try {
                sealed.signaturePicture(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (png != null && png.isNotEmpty()) pictures[BackupArchive.signatureEntry(id)] = png else without += id
        }
        StagedDatabase.openSealedRows(snapshot, barcodes, without)
        return pictures
    }

    /** A file in the cache to build a backup in before it is uploaded; the caller deletes it. */
    fun uploadFile(name: String): File = File(File(context.cacheDir, WORK_DIR), name)

    /** True when the cache has room for a backup of the whole library, built before an upload. */
    suspend fun hasRoomForUpload(): Boolean {
        val dir = File(context.cacheDir, WORK_DIR).apply { mkdirs() }
        // The snapshot and the backup are both in the cache while the backup is written.
        return dir.usableSpace >= librarySize() * 2 + SPACE_MARGIN
    }

    /**
     * Reads back a backup just written to a folder and checks every byte of it against its manifest (A11b-018). Nothing is kept
     * but the database's schema, read from a scratch copy in the cache, which is removed.
     */
    suspend fun verify(input: InputStream, passphrase: CharArray): BackupManifest = withContext(dispatchers.io) {
        val job = coroutineContext.job
        BackupArchive.verify(
            input,
            passphrase,
            File(context.cacheDir, WORK_DIR),
            checkCancelled = { job.ensureActive() },
        )
    }

    /**
     * Decrypts and checks the backup in [input] into the staging directory, ready for [confirmRestore]. [size] is the file's size
     * when the provider reports it, for the free-space check (twice the size: the staged copy, and the room the swap needs).
     *
     * On any failure the staging directory is deleted and the [BackupException] is thrown.
     */
    suspend fun stage(
        input: InputStream,
        size: Long?,
        passphrase: CharArray,
        onProgress: (done: Long) -> Unit = {},
    ): BackupManifest = withContext(dispatchers.io) {
        val layout = PendingRestore.layoutFor(context)
        layout.restoreRoot.mkdirs()
        PendingRestore.swapFor(context).discardStaging()
        if (size != null && layout.restoreRoot.usableSpace < size * 2) {
            input.close()
            throw BackupException(BackupError.NO_SPACE)
        }
        val job = coroutineContext.job
        try {
            // Cancellation is checked as the archive is read, so a person who leaves the screen stops the decryption, and the
            // catch below deletes what was staged: the backup's documents in clear.
            val manifest = BackupArchive.read(
                input,
                passphrase,
                layout.staging,
                source.schemaVersion,
                onProgress = onProgress,
                checkCancelled = { job.ensureActive() },
            )
            if (!StagedDatabase.isHealthy(layout.stagedDatabase)) throw BackupException(BackupError.VERIFY_FAILED)
            StagedDatabase.rebase(layout.stagedDatabase, manifest.filesRoot, source.filesRoot.absolutePath)
            // A backup that carries opened rows leaves a mark, so the swap seals them under this phone's key at the next start, before
            // anything reads them (R12b-010). The pictures, if any, are already under it.
            if (BackupArchive.PART_SIGNATURES in manifest.parts || BackupArchive.PART_BARCODES in manifest.parts) {
                layout.stagedSealed.mkdirs()
            }
            job.ensureActive()
            manifest
        } catch (failure: Throwable) {
            layout.staging.deleteRecursively()
            throw failure
        }
    }

    /**
     * How many documents on this phone the staged restore would remove: those whose id the backup does not hold, which were made
     * after it. Null when the count cannot be made; the preview then says nothing about it rather than a wrong number (A11a-010).
     */
    suspend fun documentsRemovedByStaged(): Long? = withContext(dispatchers.io) {
        try {
            val kept = StagedDatabase.documentIds(PendingRestore.layoutFor(context).stagedDatabase)
            documentsOnlyHere(source.documentIds(), kept)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    /** Marks the staged restore to be applied at the next start. The caller restarts the app. */
    suspend fun confirmRestore() = withContext(dispatchers.io) { PendingRestore.swapFor(context).markPending() }

    /** Deletes a staged restore the person did not confirm. */
    suspend fun discardRestore() = withContext(dispatchers.io) { PendingRestore.swapFor(context).discardStaging() }

    private companion object {
        const val WORK_DIR = "backup"

        /** Room left over beyond the estimate, so a backup never fills the phone to the last byte. */
        const val SPACE_MARGIN = 64L shl 20
    }
}

/** The documents whose id is in [live] but not in [kept]: the ones a restore to [kept] would remove (A11a-010). */
internal fun documentsOnlyHere(live: Collection<String>, kept: Set<String>): Long = live.count { it !in kept }.toLong()

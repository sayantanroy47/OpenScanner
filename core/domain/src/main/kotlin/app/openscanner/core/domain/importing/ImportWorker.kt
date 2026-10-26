// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.importing

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsLog
import app.openscanner.core.domain.work.WorkKind
import app.openscanner.core.domain.work.WorkTags
import app.openscanner.core.domain.work.WorkerResolver
import app.openscanner.core.model.DocumentId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Runs an import in the background (M1 1.12-06).
 *
 * WorkManager rather than a coroutine in the screen, because fifty photographs or a two-hundred-page PDF take as long as they
 * take, and must not stop when the person leaves the screen or the process is trimmed. The library stays interactive: pages
 * arrive one at a time and the document appears in the list as soon as its first page is in.
 *
 * The files were copied into the app before this was queued ([ImportStager]), so the work does not depend on a permission a
 * picker or a share intent granted for as long as its own screen lived.
 */
class ImportWorker(
    context: Context,
    params: WorkerParameters,
    private val job: ImportJob,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // A large batch's file list travels in a manifest file, because WorkManager's input data has a hard 10 KB cap.
        val manifestPath = inputData.getString(KEY_MANIFEST)
        val listed = manifestPath?.let { ImportManifest.read(File(it)) }
        if (manifestPath != null && listed == null) return Result.failure()
        val paths = listed?.paths ?: inputData.getStringArray(KEY_PATHS) ?: return Result.failure()
        val names = listed?.names ?: inputData.getStringArray(KEY_NAMES) ?: paths.map { File(it).name }.toTypedArray()
        val request = ImportRequest(
            files = paths.mapIndexed { index, path ->
                StagedFile(File(path), names.getOrElse(index) { File(path).name })
            },
            target = inputData.getString(KEY_TARGET)?.let(::DocumentId),
            title = inputData.getString(KEY_TITLE),
            pdfs = PdfImportMode.fromName(inputData.getString(KEY_PDFS)),
            sourceApp = inputData.getString(KEY_SOURCE_APP),
            unreadable = listed?.unreadable ?: inputData.getStringArray(KEY_UNREADABLE)?.toList().orEmpty(),
            noSpace = inputData.getBoolean(KEY_NO_SPACE, false),
        )
        val outcome = job.run(request) { done, total ->
            // The ledger's real number rides with the worker's own keys: setProgress replaces the whole progress data (Milestone R, P2).
            setProgressAsync(workDataOf(KEY_DONE to done, KEY_TOTAL to total, *WorkTags.progress(done, total)))
        }
        val output = workDataOf(
            KEY_DOCUMENTS to outcome.documents.map { it.value }.toTypedArray(),
            KEY_PAGES to outcome.pagesImported,
            KEY_FAILED to outcome.failed.toTypedArray(),
            KEY_NO_SPACE to outcome.noSpace,
        )
        // A run that imported nothing is a failure the person is told about; a partial one is a success that lists
        // what was left out. Nothing is retried: the staged files are gone, and the same files would fail the same way.
        return if (outcome.isTotalFailure) Result.failure(output) else Result.success(output)
    }

    companion object {
        const val KEY_PATHS = "paths"

        /** The path of an [ImportManifest] that holds the paths, names and unreadable names in place of the inline arrays. */
        const val KEY_MANIFEST = "manifest"
        const val KEY_NAMES = "names"
        const val KEY_TARGET = "target"
        const val KEY_TITLE = "title"
        const val KEY_PDFS = "pdfs"
        const val KEY_SOURCE_APP = "source_app"
        const val KEY_UNREADABLE = "unreadable"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_DOCUMENTS = "documents"
        const val KEY_PAGES = "pages"
        const val KEY_FAILED = "failed"

        /** Whether staging stopped because the phone was full; in the input and in the output. */
        const val KEY_NO_SPACE = "no_space"

        fun resolver(job: () -> ImportJob?): WorkerResolver = WorkerResolver { context, params ->
            job()?.let { ready -> ImportWorker(context, params, ready) }
        }
    }
}

/**
 * What [ImportStager.stageAll] copied, and the names of what it could not read.
 *
 * [noSpace] is true when copying stopped because the phone ran out of storage: the files in [unreadable] were then not
 * unreadable at all, and the screen should say the phone is full rather than that they cannot be read.
 */
data class StagedBatch(val files: List<StagedFile>, val unreadable: List<String>, val noSpace: Boolean = false)

/**
 * The file list of an import too large for WorkManager's input data (its serialised form is capped at 10 KB, which about
 * eighty shared photographs exceed). It is written beside the staged files and read once by the worker, which deletes it.
 */
internal class ImportManifest(val paths: Array<String>, val names: Array<String>, val unreadable: List<String>) {
    companion object {
        /** Reads and deletes the manifest at [file]; null when it is missing or unreadable, which fails the import. */
        fun read(file: File): ImportManifest? = try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                val count = input.readInt()
                val paths = Array(count) { input.readUTF() }
                val names = Array(count) { input.readUTF() }
                val unreadable = List(input.readInt()) { input.readUTF() }
                ImportManifest(paths, names, unreadable)
            }
        } catch (failure: IOException) {
            OsLog.w("Import", "manifest unreadable: ${failure.javaClass.simpleName}")
            null
        } finally {
            file.delete()
        }

        /** Writes [request]'s file list to [file]. */
        fun write(file: File, request: ImportRequest) {
            DataOutputStream(file.outputStream().buffered()).use { output ->
                output.writeInt(request.files.size)
                request.files.forEach { output.writeUTF(it.file.absolutePath) }
                request.files.forEach { output.writeUTF(it.displayName) }
                output.writeInt(request.unreadable.size)
                request.unreadable.forEach { output.writeUTF(it) }
            }
        }
    }
}

/** What an import is doing, for the screen that watches it. */
sealed interface ImportProgress {
    data object Queued : ImportProgress

    data class Running(val done: Int, val total: Int) : ImportProgress

    data class Finished(val outcome: ImportOutcome) : ImportProgress

    /** The work was cancelled or could not run at all. */
    data object Lost : ImportProgress
}

/** Queues imports and reports how they go. */
class ImportScheduler(private val context: Context) {
    /**
     * Queues [request] and returns the id to watch it by, or null when background work is unavailable.
     *
     * When it returns null the import will never run, so the copies [ImportStager] made for it are deleted here: nothing else
     * would ever delete them.
     */
    fun enqueue(request: ImportRequest): UUID? {
        var manifest: File? = null
        return try {
            val manager = WorkManager.getInstance(context)
            val builder = Data.Builder()
            manifest = manifestFor(request)
            if (manifest != null) {
                ImportManifest.write(manifest, request)
                builder.putString(ImportWorker.KEY_MANIFEST, manifest.absolutePath)
            } else {
                builder
                    .putStringArray(ImportWorker.KEY_PATHS, request.files.map { it.file.absolutePath }.toTypedArray())
                    .putStringArray(ImportWorker.KEY_NAMES, request.files.map { it.displayName }.toTypedArray())
                    .putStringArray(ImportWorker.KEY_UNREADABLE, request.unreadable.toTypedArray())
            }
            request.target?.let { builder.putString(ImportWorker.KEY_TARGET, it.value) }
            request.title?.let { builder.putString(ImportWorker.KEY_TITLE, it) }
            request.sourceApp?.let { builder.putString(ImportWorker.KEY_SOURCE_APP, it) }
            builder.putString(ImportWorker.KEY_PDFS, request.pdfs.name)
            builder.putBoolean(ImportWorker.KEY_NO_SPACE, request.noSpace)
            // The work chip's job for an import, about the document the pages go into when there is one (Milestone R, P2).
            val work = OneTimeWorkRequestBuilder<ImportWorker>()
                .setInputData(builder.build())
                .apply { WorkTags.tags(WorkKind.IMPORT, request.target?.value).forEach { addTag(it) } }
                .build()
            manager.enqueue(work)
            work.id
        } catch (failure: Exception) {
            // WorkManager not initialised, input data over its cap, or a manifest that could not be written: the import cannot run.
            OsLog.w("Import", "could not queue: ${failure.javaClass.simpleName}")
            manifest?.delete()
            ImportStager.discard(request.files)
            null
        }
    }

    /**
     * Where to write [request]'s file list when it is too long for the input data, or null when it fits inline. The estimate is
     * deliberately generous (the serialised form adds type tags and lengths), so the 10 KB cap is never reached.
     */
    private fun manifestFor(request: ImportRequest): File? {
        val bytes = request.files.sumOf { it.file.absolutePath.length * 3 + it.displayName.length * 3 + ENTRY_OVERHEAD } +
            request.unreadable.sumOf { it.length * 3 + ENTRY_OVERHEAD } +
            (request.title?.length ?: 0) * 3 + (request.sourceApp?.length ?: 0) * 3
        if (bytes <= INLINE_LIMIT_BYTES) return null
        val folder = request.files.firstOrNull()?.file?.parentFile ?: File(context.noBackupFilesDir, "import-requests")
        folder.mkdirs()
        return File(folder, "request-${UUID.randomUUID()}$MANIFEST_SUFFIX")
    }

    private companion object {
        /** Well under WorkManager's 10240-byte limit on serialised input data, leaving room for the other keys. */
        const val INLINE_LIMIT_BYTES = 6_000
        const val ENTRY_OVERHEAD = 8
        const val MANIFEST_SUFFIX = ".manifest"
    }

    /** The state of the import with [id], as it changes. */
    fun watch(id: UUID): Flow<ImportProgress> =
        WorkManager.getInstance(context).getWorkInfoByIdFlow(id).map { it?.toProgress() ?: ImportProgress.Lost }

    private fun WorkInfo.toProgress(): ImportProgress = when (state) {
        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> ImportProgress.Queued

        WorkInfo.State.RUNNING -> ImportProgress.Running(
            progress.getInt(ImportWorker.KEY_DONE, 0),
            progress.getInt(ImportWorker.KEY_TOTAL, 0),
        )

        WorkInfo.State.SUCCEEDED, WorkInfo.State.FAILED -> ImportProgress.Finished(
            ImportOutcome(
                documents = outputData.getStringArray(ImportWorker.KEY_DOCUMENTS).orEmpty().map(::DocumentId),
                pagesImported = outputData.getInt(ImportWorker.KEY_PAGES, 0),
                failed = outputData.getStringArray(ImportWorker.KEY_FAILED).orEmpty().toList(),
                noSpace = outputData.getBoolean(ImportWorker.KEY_NO_SPACE, false),
            ),
        )

        WorkInfo.State.CANCELLED -> ImportProgress.Lost
    }
}

/**
 * Copies chosen files into the app (M1 1.12-02, 1.12-05).
 *
 * A URI from a picker or a share intent is a grant that lasts for a screen, not for a worker, so each file is copied
 * the moment it is chosen: into its own folder, under the name the sender gave it. Only after that is the work queued.
 */
class ImportStager(
    private val resolver: ContentResolver,
    private val root: File,
    private val dispatchers: AppDispatchers,
    private val clock: () -> Long = System::nanoTime,
) {
    /** Copies [uris]; one that cannot be read is left out, and the rest are returned in order. */
    suspend fun stage(uris: List<Uri>): List<StagedFile> = stageAll(uris).files

    /**
     * Copies [uris] like [stage], and names the ones it could not read, so the import can report them by name rather than
     * drop them without a word.
     */
    suspend fun stageAll(uris: List<Uri>): StagedBatch = withContext(dispatchers.io) {
        val batch = File(root, clock().toString()).apply { mkdirs() }
        // The marker says this folder is a staging batch, so cleanup may remove the folder itself once its files are gone.
        runCatching { File(batch, BATCH_MARKER).createNewFile() }
        val files = ArrayList<StagedFile>(uris.size)
        val unreadable = ArrayList<String>()
        var noSpace = false
        try {
            uris.forEachIndexed { index, uri ->
                // The copy loop blocks without suspending, so a screen that went away must be noticed here, between files.
                currentCoroutineContext().ensureActive()
                val name = displayNameOf(uri) ?: "file-$index"
                if (noSpace) {
                    unreadable += name
                    return@forEachIndexed
                }
                val target = File(batch, "${index.toString().padStart(3, '0')}-${safe(name)}")
                val copied = try {
                    resolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it) } } != null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    // A full phone is not an unreadable file: stop copying, and let the screen say why.
                    if (failure is IOException && batch.usableSpace < LOW_SPACE_BYTES) noSpace = true
                    false
                }
                if (copied) {
                    files += StagedFile(target, name)
                } else {
                    // A copy that failed part way is not a file to import, and must not be left in the staging folder.
                    target.delete()
                    unreadable += name
                }
            }
        } catch (cancelled: CancellationException) {
            // Nothing will import what was copied before the cancellation.
            discard(files)
            removeBatchFolder(batch)
            throw cancelled
        }
        if (files.isEmpty()) removeBatchFolder(batch)
        StagedBatch(files, unreadable, noSpace)
    }

    /**
     * Deletes staging batch folders under the root last changed more than [maxAgeMillis] ago: the copies of an import whose
     * work never ran (the process died between staging and queueing, or the work was cancelled before it started). Meant to
     * run once at startup; an import is queued within moments of staging and runs at once, so a day-old batch is abandoned.
     * Returns how many folders it deleted.
     */
    suspend fun sweepStale(maxAgeMillis: Long = STALE_AFTER_MILLIS, now: Long = System.currentTimeMillis()): Int =
        withContext(dispatchers.io) {
            val stale = root.listFiles()?.filter { it.isDirectory && now - it.lastModified() > maxAgeMillis }.orEmpty()
            stale.count { it.deleteRecursively() }
        }

    private fun displayNameOf(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment

    /** A name that is safe as a file name on every filesystem the app writes to. */
    private fun safe(name: String): String = name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(MAX_NAME)

    companion object {
        private const val MAX_NAME = 80

        /** The empty file that marks a folder as a staging batch, which cleanup may delete once it holds nothing else. */
        internal const val BATCH_MARKER = ".batch"

        /** Below this much free space, a failed copy is taken to be a full phone rather than an unreadable file. */
        private const val LOW_SPACE_BYTES = 8L * 1024 * 1024

        private const val STALE_AFTER_MILLIS = 24L * 60 * 60 * 1000

        /**
         * Deletes [files] and then each staging batch folder they leave empty. Only folders that [stageAll] made (they hold the
         * [BATCH_MARKER]) are removed, so a caller's own folder is never deleted with its last file.
         */
        fun discard(files: List<StagedFile>) {
            files.forEach { it.file.delete() }
            files.mapNotNull { it.file.parentFile }.distinct().forEach(::removeBatchFolder)
        }

        private fun removeBatchFolder(folder: File) {
            val marker = File(folder, BATCH_MARKER)
            if (!marker.exists()) return
            val others = folder.listFiles()?.filter { it.name != BATCH_MARKER }.orEmpty()
            if (others.isNotEmpty()) return
            marker.delete()
            folder.delete()
        }
    }
}

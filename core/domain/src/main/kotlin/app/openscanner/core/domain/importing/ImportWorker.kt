// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.importing

import android.annotation.SuppressLint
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
import app.openscanner.core.model.PageId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.security.DigestInputStream
import java.security.MessageDigest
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
        // The hashes staging took (A9-D01); an empty entry, or none at all from a request queued by an older build, is "not known".
        val hashes = listed?.hashes ?: inputData.getStringArray(KEY_HASHES)
        val request = ImportRequest(
            files = paths.mapIndexed { index, path ->
                StagedFile(
                    file = File(path),
                    displayName = names.getOrElse(index) { File(path).name },
                    sha256 = hashes?.getOrNull(index)?.takeIf { it.isNotEmpty() },
                )
            },
            target = inputData.getString(KEY_TARGET)?.let(::DocumentId),
            title = inputData.getString(KEY_TITLE),
            pdfs = PdfImportMode.fromName(inputData.getString(KEY_PDFS)),
            sourceApp = inputData.getString(KEY_SOURCE_APP),
            unreadable = listed?.unreadable ?: inputData.getStringArray(KEY_UNREADABLE)?.toList().orEmpty(),
            noSpace = inputData.getBoolean(KEY_NO_SPACE, false),
        )
        // The name the work sheet shows for this import, so its row says which file it is, not only "Importing" (D3-031).
        val shown = request.title ?: shownName(names)
        val outcome = try {
            job.run(request) { done, total ->
                // The ledger's real number rides with the worker's own keys: setProgress replaces the whole progress data (Milestone R, P2).
                setProgressAsync(workDataOf(KEY_DONE to done, KEY_TOTAL to total, *WorkTags.progress(done, total, shown)))
            }
        } catch (cancelled: CancellationException) {
            // Stopped. The system runs the work again, and the job goes on where it stopped from the ledger it left beside the
            // files (R02-011), so the files and the manifest stay. Cancelled by the person, it never runs again: they go now.
            // `stopReason` is marked API 31, but WorkManager keeps the reason itself on every version: a cancel passes
            // STOP_REASON_CANCELLED_BY_APP to the worker on API 26 too (Processor.stopAndCancelWork), so the check holds there.
            @SuppressLint("NewApi")
            val reason = stopReason
            if (reason == WorkInfo.STOP_REASON_CANCELLED_BY_APP) {
                job.abandon(request)
                manifestPath?.let { File(it).delete() }
                ImportStager.discard(request.files)
            }
            throw cancelled
        }
        // Over: the manifest is no longer needed by a retry, and the staging folder it held open goes with it.
        manifestPath?.let { File(it).delete() }
        ImportStager.discard(request.files)
        val output = workDataOf(
            // Progress is cleared when the work ends, so the finished row keeps its name from the output.
            WorkTags.KEY_TITLE to shown,
            KEY_DOCUMENTS to outcome.documents.map { it.value }.toTypedArray(),
            KEY_PAGES to outcome.pagesImported,
            KEY_FAILED to outcome.failed.toTypedArray(),
            KEY_PROTECTED to outcome.protectedFiles.toTypedArray(),
            KEY_NO_SPACE to outcome.noSpace,
            // Capped: the output shares WorkManager's 10 KB limit, and an import of more pictures than this is checked from the
            // Review's "Check the crops" instead, where every page is.
            KEY_CHECK_PAGES to outcome.checkPages.take(MAX_CHECK_PAGES).map { it.value }.toTypedArray(),
        )
        // A run that imported nothing is a failure the person is told about; a partial one is a success that lists
        // what was left out. Nothing is retried: the staged files are gone, and the same files would fail the same way.
        return if (outcome.isTotalFailure) Result.failure(output) else Result.success(output)
    }

    companion object {
        /**
         * The name an import is shown under on the work sheet: its first file's name without the extension, with "+N" when it brings
         * several (D3-031). Null when there is no name to show.
         */
        fun shownName(names: Array<String>): String? {
            val first = names.firstOrNull()?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: return null
            return if (names.size > 1) "$first +${names.size - 1}" else first
        }

        const val KEY_PATHS = "paths"

        /** The path of an [ImportManifest] that holds the paths, names and unreadable names in place of the inline arrays. */
        const val KEY_MANIFEST = "manifest"
        const val KEY_NAMES = "names"

        /** The SHA-256 of each staged file, in the order of [KEY_PATHS]; an empty string where it is not known (A9-D01). */
        const val KEY_HASHES = "hashes"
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
        const val KEY_PROTECTED = "protected"

        /** Whether staging stopped because the phone was full; in the input and in the output. */
        const val KEY_NO_SPACE = "no_space"

        /** The ids of the pages made from pictures, whose crop the import screen asks the person to check ([ImportOutcome.checkPages]). */
        const val KEY_CHECK_PAGES = "check_pages"

        /** The most page ids the output carries: 120 ids of 36 characters stay well inside WorkManager's 10 KB output limit. */
        const val MAX_CHECK_PAGES = 120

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

/** A staged batch kept for the import screen ([ImportStager.hold]), with the label of the app that shared it in. */
data class HeldBatch(val batch: StagedBatch, val sourceApp: String?)

/**
 * The file list of an import too large for WorkManager's input data (its serialised form is capped at 10 KB, which about
 * eighty shared photographs exceed). It is written beside the staged files and read once by the worker, which deletes it.
 */
internal class ImportManifest(
    val paths: Array<String>,
    val names: Array<String>,
    val unreadable: List<String>,
    /** The staged files' hashes (A9-D01), or null for a manifest an older build wrote, which ends before them. */
    val hashes: Array<String>? = null,
) {
    companion object {
        /**
         * Reads the manifest at [file]; null when it is missing or unreadable, which fails the import. It is not deleted here: a run the
         * system stops is run again and reads it again (R02-011); the worker deletes it when the import is over.
         */
        fun read(file: File): ImportManifest? = try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                val count = input.readInt()
                val paths = Array(count) { input.readUTF() }
                val names = Array(count) { input.readUTF() }
                val unreadable = List(input.readInt()) { input.readUTF() }
                val hashes = try {
                    Array(input.readInt()) { input.readUTF() }.takeIf { it.size == count }
                } catch (_: EOFException) {
                    null
                }
                ImportManifest(paths, names, unreadable, hashes)
            }
        } catch (failure: IOException) {
            OsLog.w("Import", "manifest unreadable: ${failure.javaClass.simpleName}")
            file.delete()
            null
        }

        /** Writes [request]'s file list to [file]. */
        fun write(file: File, request: ImportRequest) {
            DataOutputStream(file.outputStream().buffered()).use { output ->
                output.writeInt(request.files.size)
                request.files.forEach { output.writeUTF(it.file.absolutePath) }
                request.files.forEach { output.writeUTF(it.displayName) }
                output.writeInt(request.unreadable.size)
                request.unreadable.forEach { output.writeUTF(it) }
                // Last, so a reader from before hashes stops where it always did.
                output.writeInt(request.files.size)
                request.files.forEach { output.writeUTF(it.sha256.orEmpty()) }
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
                    .putStringArray(ImportWorker.KEY_HASHES, request.files.map { it.sha256.orEmpty() }.toTypedArray())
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
        val bytes = request.files.sumOf {
            it.file.absolutePath.length * 3 + it.displayName.length * 3 + (it.sha256?.length ?: 0) * 3 + ENTRY_OVERHEAD * 2
        } +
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
                protectedFiles = outputData.getStringArray(ImportWorker.KEY_PROTECTED).orEmpty().toList(),
                noSpace = outputData.getBoolean(ImportWorker.KEY_NO_SPACE, false),
                checkPages = outputData.getStringArray(ImportWorker.KEY_CHECK_PAGES).orEmpty().map(::PageId),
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
                // The file's SHA-256 is taken while it is copied (A9-D01): the copy reads every byte anyway, so the duplicate check
                // costs no second read. Off the main thread, streamed, like the copy.
                val digest = MessageDigest.getInstance(SHA_256)
                val copied = try {
                    resolver.openInputStream(uri)?.use { input ->
                        DigestInputStream(input, digest).use { hashing -> target.outputStream().use { hashing.copyTo(it) } }
                    } != null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    // A full phone is not an unreadable file: stop copying, and let the screen say why.
                    if (failure is IOException && batch.usableSpace < LOW_SPACE_BYTES) noSpace = true
                    false
                }
                if (copied) {
                    files += StagedFile(target, name, sha256 = digest.digest().toHex())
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
        if (files.isEmpty()) {
            removeBatchFolder(batch)
            // Nothing to import came of these. Said in the log, because a caller that gets no files back cannot tell a full phone from
            // files that cannot be read (A7b-023).
            OsLog.w("Import", "nothing staged from ${uris.size} files (phone full: $noSpace, unreadable: ${unreadable.size})")
        }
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

    /**
     * Keeps a staged [batch] for the import screen to take (X7-012): the share target stages what it was sent, finds some of it is
     * already in the library, and hands the batch to the screen that asks the person, which runs in another activity. A small file
     * beside the copies names them, so the batch outlives the share target and a screen rebuilt after the process was stopped finds
     * it again. Returns the batch's id, or null when it cannot be kept (the import then goes ahead as before).
     */
    suspend fun hold(batch: StagedBatch, sourceApp: String?): String? = withContext(dispatchers.io) {
        val folder = batch.files.firstOrNull()?.file?.parentFile ?: return@withContext null
        if (folder.parentFile?.canonicalFile != root.canonicalFile || batch.files.any { it.file.parentFile != folder }) {
            return@withContext null
        }
        val written = runCatching {
            DataOutputStream(File(folder, HELD_MANIFEST).outputStream().buffered()).use { output ->
                output.writeInt(HELD_VERSION)
                output.writeUTF(sourceApp.orEmpty())
                output.writeBoolean(batch.noSpace)
                output.writeInt(batch.files.size)
                batch.files.forEach { staged ->
                    output.writeUTF(staged.file.name)
                    output.writeUTF(staged.displayName)
                    output.writeUTF(staged.sha256.orEmpty())
                }
                output.writeInt(batch.unreadable.size)
                batch.unreadable.forEach { output.writeUTF(it) }
            }
        }.isSuccess
        if (!written) File(folder, HELD_MANIFEST).delete()
        if (written) folder.name else null
    }

    /**
     * The batch [hold] kept under [id], or null when there is none (taken and released, swept, or not a batch id). The files are read
     * from the batch folder only, by their own names, so an id from an intent cannot point anywhere else.
     */
    suspend fun held(id: String): HeldBatch? = withContext(dispatchers.io) {
        if (id.isEmpty() || !id.all { it.isDigit() }) return@withContext null
        val folder = File(root, id)
        val manifest = File(folder, HELD_MANIFEST)
        if (!manifest.isFile) return@withContext null
        try {
            DataInputStream(manifest.inputStream().buffered()).use { input ->
                if (input.readInt() != HELD_VERSION) return@withContext null
                val sourceApp = input.readUTF().ifEmpty { null }
                val noSpace = input.readBoolean()
                val files = List(input.readInt()) {
                    val name = input.readUTF()
                    val displayName = input.readUTF()
                    val hash = input.readUTF().ifEmpty { null }
                    Triple(name, displayName, hash)
                }.mapNotNull { (name, displayName, hash) ->
                    val file = File(folder, name)
                    val inside = !name.contains('/') && !name.contains('\\') && name != ".." && file.isFile
                    if (inside) StagedFile(file, displayName, hash) else null
                }
                val unreadable = List(input.readInt()) { input.readUTF() }
                HeldBatch(StagedBatch(files, unreadable, noSpace), sourceApp)
            }
        } catch (failure: IOException) {
            OsLog.w("Import", "held batch unreadable: ${failure.javaClass.simpleName}")
            null
        }
    }

    /**
     * Forgets the batch kept under [id], once the person has answered: the copies are then imported or discarded like any other, and
     * their folder goes with the last of them. Does nothing for an id that is not one.
     */
    fun release(id: String) {
        if (id.isEmpty() || !id.all { it.isDigit() }) return
        File(File(root, id), HELD_MANIFEST).delete()
    }

    private fun displayNameOf(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment

    /** A name that is safe as a file name on every filesystem the app writes to. */
    private fun safe(name: String): String = name.replace(UNSAFE_NAME_CHARS, "_").take(MAX_NAME)

    companion object {
        private const val MAX_NAME = 80
        private const val SHA_256 = "SHA-256"

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
        private val UNSAFE_NAME_CHARS = Regex("[^A-Za-z0-9._-]")

        /** The empty file that marks a folder as a staging batch, which cleanup may delete once it holds nothing else. */
        internal const val BATCH_MARKER = ".batch"

        /** The file [hold] writes beside a batch kept for the import screen; it keeps the folder until [release] removes it. */
        internal const val HELD_MANIFEST = ".held"

        private const val HELD_VERSION = 1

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

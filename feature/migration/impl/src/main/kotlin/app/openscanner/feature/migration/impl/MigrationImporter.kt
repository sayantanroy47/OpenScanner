// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.migration.impl

import android.content.Context
import androidx.core.net.toUri
import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsLog
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.domain.importing.ImportFormat
import app.openscanner.core.domain.importing.ImportJob
import app.openscanner.core.domain.importing.ImportOutcome
import app.openscanner.core.domain.importing.ImportRequest
import app.openscanner.core.domain.importing.ImportSniffer
import app.openscanner.core.domain.importing.PdfImportMode
import app.openscanner.core.domain.importing.StagedFile
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentKind
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.SourceMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * The import cannot go on: the person's permission to the folder or ZIP is gone, or the phone is full (A11b-023). It stops the run
 * and says why, unlike a single file that cannot be read, which is listed as skipped and the rest carry on.
 */
class MigrationStoppedException(val reason: Reason) : IOException(reason.name) {
    /** [STOPPED_BY_PERSON]: the person pressed Stop; the manifest and copies are kept, and Resume continues (A11a-011). */
    enum class Reason { ACCESS_LOST, NO_SPACE, STOPPED_BY_PERSON }
}

/** What a finished migration made and left out (FR-LIB-018). [names] lists at most [MigrationImporter.MAX_NAMES] of the skipped files. */
data class MigrationOutcome(
    val documents: Int,
    val importedFiles: Int,
    val skipped: Int,
    val names: List<String>,
    /** The name of the folder the documents were put in, or null when they went to the top level. */
    val folderName: String?,
)

/**
 * Imports a migration's items through the app's own import path, one batch at a time, and keeps a resumable record of it
 * (FR-LIB-018, D8).
 *
 * **What each item becomes.** A PDF item is one [ImportRequest] with one file and [PdfImportMode.DOCUMENT], so the PDF is kept
 * as the document it is. A picture item is several requests of up to [BATCH] pictures: the first makes the document, the
 * rest append to it through `target`. Pictures go through the same [ImportJob] as a photograph, so OCR and processing follow in
 * the background exactly as they do for any import. Each request copies its files into the app first, because the job deletes
 * what it is given.
 *
 * **Resuming without duplicates.** The manifest is rewritten before an item starts (as RUNNING) and after each batch, with the
 * document's id and how many files are done. A worker killed in the middle of a batch leaves RUNNING behind, and the next run:
 *
 * - for a PDF item, looks for a document already made from it since the job started (carrying the item's working title, not
 *   already recorded) and takes it, or else makes it again. The working title is unique to the item and the real title is put
 *   back when the item finishes;
 * - for a picture item, deletes any pages past the count the last saved batch left (the killed batch's partial pages), so the
 *   batch can be imported once, whole.
 *
 * Only a worker killed between a batch's last page and the manifest write can leave a single duplicate, and then only of the
 * one file that was being written. Cancellation is not caught, so a stopped worker stops where it is and the manifest keeps the
 * last saved state.
 */
class MigrationImporter(
    private val context: Context,
    private val importJob: ImportJob,
    private val repository: DocumentRepository,
    private val folders: FolderRepository,
    private val dispatchers: AppDispatchers,
    private val store: MigrationStore = MigrationStore(File(context.filesDir, "migration")),
    private val labels: ResourceMigrationLabels = ResourceMigrationLabels(context),
    private val imported: ImportedSources = ImportedSources(File(context.filesDir, ImportedSources.DIR)),
) {
    /** Runs (or resumes) the migration [jobId]. [onProgress] is told `(files done, files in all)` after each batch. Null when the job is gone. */
    suspend fun run(jobId: String, onProgress: suspend (done: Int, total: Int) -> Unit): MigrationOutcome? =
        withContext(dispatchers.io) {
            var manifest = store.read(jobId) ?: return@withContext null
            stopIfAsked(jobId)
            manifest = ensureFolder(manifest)
            store.write(manifest)
            val total = MigrationLedger.filesTotal(manifest)
            for (item in MigrationLedger.remaining(manifest)) {
                stopIfAsked(jobId)
                manifest = when (item.kind) {
                    ItemKind.PDF -> importPdf(manifest, item, onProgress, total)
                    ItemKind.PICTURES -> importPictures(manifest, item, onProgress, total)
                }
            }
            val outcome = outcomeOf(manifest)
            OsLog.i("Migration", "imported ${outcome.documents} documents, ${outcome.skipped} skipped")
            store.delete(jobId)
            outcome
        }

    /**
     * Ends the run when the person asked it to stop. Called between files and between batches, where the manifest is saved, so the
     * stop keeps every batch already imported and Resume continues from the next one (A11a-011).
     */
    private fun stopIfAsked(jobId: String) {
        if (store.stopRequested(jobId)) throw MigrationStoppedException(MigrationStoppedException.Reason.STOPPED_BY_PERSON)
    }

    /**
     * Removes what the job [jobId] left, its manifest and its extracted files, for an import that will not be resumed. The
     * documents it already made stay in the library.
     */
    suspend fun discard(jobId: String) {
        withContext(NonCancellable) {
            // Documents still under their working title get the real one back, so the library keeps no tag (A11b-022).
            store.read(jobId)?.let { manifest ->
                for (item in manifest.plan.items) {
                    // A document a killed batch made before the manifest was saved is not recorded, but still carries the working title.
                    val unrecorded = item.workingTitle?.takeIf { item.state == ItemState.RUNNING }?.let { working ->
                        val kind = if (item.kind == ItemKind.PDF) DocumentKind.PDF else DocumentKind.SCAN
                        findImported(manifest, kind, working)?.let { listOf(it.id) }
                    }.orEmpty()
                    restoreTitle(item, item.documentIds.map(::DocumentId) + unrecorded)
                }
            }
            runCatching { store.delete(jobId) }
        }
    }

    /** The title a document of [item] carries while it is imported: the working title, made once and kept in the manifest (A11b-022). */
    private fun workingTitleOf(item: MigrationItem): String = item.workingTitle ?: when (item.state) {
        // A killed worker from before working titles were kept: its document is found by the title it was given.
        ItemState.RUNNING -> item.title

        else -> "${item.title} (${UUID.randomUUID().toString().take(TAG_LENGTH)})"
    }

    /** Puts [item]'s real title back on [documents], made under its working title. */
    private suspend fun restoreTitle(item: MigrationItem, documents: List<DocumentId>) {
        val working = item.workingTitle ?: return
        if (working == item.title) return
        for (id in documents) repository.rename(id, item.title)
    }

    /**
     * Makes the "<App> import" folder once, when the person chose one. A name already taken gets a counter, and when no name
     * can be made the documents go to the top level rather than stopping the import.
     */
    private suspend fun ensureFolder(manifest: MigrationManifest): MigrationManifest {
        if (!manifest.keepInNewFolder || manifest.folderAttempted) return manifest
        val base = labels.folderName(ScanApp.valueOf(manifest.plan.app))
        val candidates = listOf(base, "$base (2)", "$base (3)")
        var folderId: String? = null
        for (candidate in candidates) {
            val created = folders.create(candidate, parent = null).getOrNull()
            if (created != null) {
                folderId = created.id.value
                break
            }
        }
        return manifest.copy(folderAttempted = true, folderId = folderId)
    }

    private suspend fun importPdf(
        manifest: MigrationManifest,
        item: MigrationItem,
        onProgress: suspend (Int, Int) -> Unit,
        total: Int,
    ): MigrationManifest {
        val working = workingTitleOf(item)
        if (item.state == ItemState.RUNNING) {
            // A document a stopped worker recorded before it put the real title back is found by its id; one it made and did not
            // record still carries the working title.
            val earlier = item.documentIds.firstOrNull()?.let { repository.document(DocumentId(it)) }
                ?: findImported(manifest, DocumentKind.PDF, working)
            if (earlier != null) {
                val done = item.copy(
                    state = ItemState.DONE,
                    workingTitle = working,
                    documentIds = listOf(earlier.id.value),
                    filesDone = item.files.size,
                )
                return finish(manifest, done, listOf(earlier.id), onProgress, total)
            }
        }
        var current = item.copy(state = ItemState.RUNNING, workingTitle = working, documentIds = emptyList(), failed = emptyList())
        var next = save(manifest, current)
        val file = item.files.single()
        val staged = stage(manifest.jobId, file, item.kind)
        val outcome = if (staged == null) {
            ImportOutcome(documents = emptyList(), pagesImported = 0, failed = listOf(file.name))
        } else {
            importOrFail(
                ImportRequest(files = listOf(staged), title = working, pdfs = PdfImportMode.DOCUMENT),
                failedNames = listOf(file.name),
            )
        }
        current = current.copy(
            state = ItemState.DONE,
            documentIds = outcome.documents.map { it.value },
            filesDone = item.files.size,
            failed = outcome.failed,
        )
        next = finish(next, current, outcome.documents, onProgress, total)
        return next
    }

    private suspend fun importPictures(
        manifest: MigrationManifest,
        item: MigrationItem,
        onProgress: suspend (Int, Int) -> Unit,
        total: Int,
    ): MigrationManifest {
        val working = workingTitleOf(item)
        var document: DocumentId? = item.documentIds.firstOrNull()?.let(::DocumentId)
        var done = item.filesDone
        val failed = item.failed.toMutableList()
        if (item.state == ItemState.RUNNING) {
            if (document == null) {
                // A worker killed in its first batch may already have made the document. It is adopted, emptied of the batch.
                findImported(manifest, DocumentKind.SCAN, working)?.let { earlier ->
                    document = earlier.id
                    done = 0
                    trimPages(earlier.id, keep = 0)
                }
            } else {
                trimPages(document, keep = item.pageCountAfterBatch)
            }
        }
        var current = item.copy(
            state = ItemState.RUNNING,
            workingTitle = working,
            documentIds = listOfNotNull(document).map { it.value },
            filesDone = done,
            failed = failed.toList(),
        )
        var next = save(manifest, current)

        for (batch in item.files.drop(done).chunked(BATCH)) {
            // Between batches, so the manifest already says how far the item got (A11a-011).
            stopIfAsked(manifest.jobId)
            val staged = ArrayList<StagedFile>()
            for (file in batch) {
                val copy = stage(manifest.jobId, file, item.kind)
                if (copy == null) failed += file.name else staged += copy
            }
            if (staged.isNotEmpty()) {
                val outcome = importOrFail(
                    ImportRequest(files = staged, target = document, title = working),
                    failedNames = staged.map { it.displayName },
                )
                failed += outcome.failed
                if (document == null) document = outcome.documents.firstOrNull()
            }
            done += batch.size
            val pages = document?.let { repository.document(it)?.pageCount } ?: -1
            current = current.copy(
                documentIds = listOfNotNull(document).map { it.value },
                filesDone = done,
                pageCountAfterBatch = pages,
                failed = failed.toList(),
            )
            next = save(next, current)
            onProgress(MigrationLedger.filesDone(next), total)
        }
        current = current.copy(state = ItemState.DONE, filesDone = item.files.size)
        return finish(next, current, listOfNotNull(document), onProgress, total)
    }

    /** Marks [item] done, puts its documents where the migration says, and saves. */
    private suspend fun finish(
        manifest: MigrationManifest,
        item: MigrationItem,
        documents: List<DocumentId>,
        onProgress: suspend (Int, Int) -> Unit,
        total: Int,
    ): MigrationManifest {
        val folder = manifest.folderId?.let(::FolderId)
        val createdAt = item.createdAtMillis
        for (id in documents) {
            repository.setCreatedAt(id, createdAt)
        }
        // Recorded as RUNNING before the real title goes back: a worker stopped after the rename finds its document by id, since the
        // working title it would search for is gone and the file would be imported a second time.
        val recorded = save(manifest, item.copy(state = ItemState.RUNNING))
        restoreTitle(item, documents)
        if (folder != null && documents.isNotEmpty()) repository.moveToFolder(documents, folder)
        val saved = save(recorded, item.copy(state = ItemState.DONE))
        // The files this item brought in are recorded, so the same source imported again leaves them out (R12b-013). A file that
        // could not be read made nothing, so it stays importable.
        imported.record(importedFingerprints(item, documents))
        onProgress(MigrationLedger.filesDone(saved), total)
        return saved
    }

    /** Saves [item] in [manifest] and returns the manifest it makes. */
    private fun save(manifest: MigrationManifest, item: MigrationItem): MigrationManifest {
        val next = MigrationLedger.replace(manifest, item)
        store.write(next)
        return next
    }

    /**
     * Runs [request] through the import job. A failure the job reports as an exception is the files' failure, not the migration's:
     * they are listed as unreadable and the rest carry on. Cancellation is not caught.
     */
    private suspend fun importOrFail(request: ImportRequest, failedNames: List<String>): ImportOutcome = try {
        importJob.run(request)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        OsLog.w("Migration", "a batch could not be imported: ${failure::class.simpleName}")
        ImportOutcome(documents = emptyList(), pagesImported = 0, failed = failedNames)
    }

    /** Deletes the pages of [document] past the first [keep]: what a killed batch left partly written. Nothing to do when [keep] is negative. */
    private suspend fun trimPages(document: DocumentId?, keep: Int) {
        if (document == null || keep < 0) return
        val pages = repository.pages(document).sortedBy { it.index }
        if (pages.size <= keep) return
        val removed = repository.deletePages(pages.drop(keep).map { it.id }).getOrNull().orEmpty()
        // The rows are gone and nothing can bring these pages back, so their files go too: deletePages leaves them, for an Undo
        // this path does not offer, and no sweep reclaims a page folder later.
        withContext(dispatchers.io) {
            removed.forEach { page ->
                val folder = File(page.originalPath).parentFile
                if (folder != null && folder.name == page.id.value) folder.deleteRecursively()
            }
        }
    }

    /**
     * A document of this migration that a killed worker made before its manifest was saved: carries the item's [working] title,
     * made by the import path since the job started, and not already recorded by an item. Null when there is none. The working title
     * is unique to the item, so a document the person made meanwhile is never taken (A11b-022).
     */
    private suspend fun findImported(manifest: MigrationManifest, kind: DocumentKind, working: String): Document? {
        val recorded = MigrationLedger.documentIds(manifest).toSet()
        return repository.observeLive().first().firstOrNull { document ->
            document.title == working &&
                document.kind == kind &&
                document.sourceMode == SourceMode.IMPORT &&
                document.id.value !in recorded &&
                document.updatedAt.toEpochMilliseconds() >= manifest.startedAtMillis
        }
    }

    /**
     * Copies [file] into the job's staging folder, from its document URI or its extracted path. Null when it cannot be read: the
     * file is then listed as skipped.
     */
    private fun stage(jobId: String, file: PlannedFile, kind: ItemKind): StagedFile? {
        val dir = store.stagingDir(jobId).apply { mkdirs() }
        val target = File(dir, UUID.randomUUID().toString() + "-" + safeName(file.name))
        try {
            if (file.locator.startsWith("content:")) {
                val input = context.contentResolver.openInputStream(file.locator.toUri()) ?: error("no stream")
                input.use { source -> target.outputStream().use { source.copyTo(it) } }
            } else {
                File(file.locator).copyTo(target, overwrite = true)
            }
        } catch (denied: SecurityException) {
            // The person's grant to the folder or ZIP was taken back: no later file can be read either, so the import stops.
            target.delete()
            throw MigrationStoppedException(MigrationStoppedException.Reason.ACCESS_LOST)
        } catch (full: IOException) {
            target.delete()
            // A full phone stops the import too: the rest would fail the same way, and a skip list would hide it (A11b-023).
            if (isOutOfSpace(full)) throw MigrationStoppedException(MigrationStoppedException.Reason.NO_SPACE)
            return null
        } catch (unreadable: Exception) {
            target.delete()
            return null
        }
        // The bytes are the authority: a file whose name says picture and whose bytes are not one is left out, not imported (A11b-025).
        val head = runCatching { target.inputStream().use { readHead(it, ImportSniffer.HEAD_BYTES) } }.getOrNull()
        if (head == null || !kindMatches(kind, ImportSniffer.detect(head))) {
            target.delete()
            return null
        }
        return StagedFile(target, file.name)
    }

    /** True when [format] is what an item of [kind] holds: a PDF for a PDF item, a picture for a picture item. */
    private fun kindMatches(kind: ItemKind, format: ImportFormat): Boolean = when (kind) {
        ItemKind.PDF -> format == ImportFormat.PDF
        ItemKind.PICTURES -> format == ImportFormat.JPEG || format == ImportFormat.PNG || format == ImportFormat.WEBP
    }

    private fun safeName(name: String): String = name.replace(Regex("[^A-Za-z0-9._-]"), "_").takeLast(MAX_NAME)

    /** What the finished manifest made: documents, files imported, and the names of what was left out. */
    private suspend fun outcomeOf(manifest: MigrationManifest): MigrationOutcome {
        val itemFailures = manifest.plan.items.flatMap { it.failed }
        val skippedNames = manifest.plan.skipped.map { it.name } + itemFailures
        val folderName = manifest.folderId?.let { folders.folder(FolderId(it))?.name }
        return MigrationOutcome(
            documents = MigrationLedger.documentIds(manifest).size,
            importedFiles = MigrationLedger.filesDone(manifest) - itemFailures.size,
            skipped = skippedNames.size,
            names = skippedNames.take(MAX_NAMES),
            folderName = folderName,
        )
    }

    companion object {
        /**
         * The fingerprints of the files [item] brought into the library: none when it made no document, and never one of the files
         * it lists as failed (R12b-013).
         */
        internal fun importedFingerprints(item: MigrationItem, documents: List<DocumentId>): List<String> {
            if (documents.isEmpty()) return emptyList()
            val failed = item.failed.toSet()
            return item.files.filter { it.name !in failed }.mapNotNull { it.fingerprint }
        }

        /** Pictures per import request. A batch is what a killed worker repeats, so it stays small. */
        const val BATCH = 25

        /** Characters of the random tag that makes an item's working title unique. */
        private const val TAG_LENGTH = 8

        /** True for the error a full disk gives a write. */
        internal fun isOutOfSpace(failure: IOException): Boolean =
            failure.message?.contains("No space left", ignoreCase = true) == true

        /** The most skipped names a result carries; the rest are counted. WorkManager data is limited in size. */
        const val MAX_NAMES = 100

        private const val MAX_NAME = 80
    }
}

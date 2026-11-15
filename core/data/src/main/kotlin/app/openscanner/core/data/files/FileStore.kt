// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.files

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.PageId
import app.openscanner.core.model.StorageBreakdown
import app.openscanner.core.model.VersionId
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

/**
 * The app's storage layout (ARD §7.3).
 *
 * ```
 * files/
 *   docs/{docId}/
 *     pages/{pageId}/original.jpg       # immutable capture
 *     pages/{pageId}/render_{hash}.jpg  # cache, keyed by recipe hash + engine version (a JPEG, as the renderer writes it)
 *     pages/{pageId}/thumb_{rev}.webp   # cache
 *     pages/{pageId}/ocr.json
 *     versions/{versionId}.json
 *   shared/                             # FileProvider's only exposed directory
 * cache/
 *   export/{specHash}.{pdf|zip|...}     # disposable export artifacts
 * ```
 *
 * Every write is atomic: `*.tmp` → `fsync` → `rename` (ARD §7.5). The database row that points at a
 * file is only written after the rename, so a process death can never leave a row pointing at a
 * half-written file (NFR-REL-002).
 */
class FileStore(
    private val filesDir: File,
    private val cacheDir: File,
    private val dispatchers: AppDispatchers,
) {
    private val docsRoot: File get() = File(filesDir, "docs")
    private val sharedRoot: File get() = File(filesDir, "shared")
    private val exportRoot: File get() = File(cacheDir, "export")

    /** The directory that holds one document's files. */
    fun documentDir(documentId: DocumentId): File = File(docsRoot, documentId.value)

    /**
     * The PDF a PDF document was imported from, kept exactly as it was given (M3 3.1, FR-CAP-012). The viewer reads this file;
     * a PDF document has no page files.
     */
    fun pdfOriginal(documentId: DocumentId): File = File(documentDir(documentId), "original.pdf")

    /** The first page of a PDF document, as the small picture the library card shows (M3 3.1). */
    fun pdfCover(documentId: DocumentId): File = File(documentDir(documentId), "cover.jpg")

    /** The directory that holds one page's files. */
    fun pageDir(documentId: DocumentId, pageId: PageId): File =
        File(File(documentDir(documentId), "pages"), pageId.value)

    /** The immutable original of a page. */
    fun originalFile(documentId: DocumentId, pageId: PageId, extension: String = "jpg"): File =
        File(pageDir(documentId, pageId), "original.$extension")

    /** The cached render of a page, keyed by the recipe content hash and the engine version. */
    fun renderFile(
        documentId: DocumentId,
        pageId: PageId,
        revision: String,
        extension: String = "jpg",
    ): File = File(pageDir(documentId, pageId), "render_${revision.sanitised()}.$extension")

    /**
     * The cached thumbnail of a page. Each new thumbnail gets its own [revision] in the name: screens load a thumbnail by its path,
     * so one rewritten in place under the same name kept showing the old picture after a rotate or a filter.
     */
    fun thumbFile(documentId: DocumentId, pageId: PageId, revision: String? = null): File =
        File(pageDir(documentId, pageId), if (revision == null) "thumb.webp" else "thumb_${revision.sanitised()}.webp")

    /** A page's table, as the cells the person last saw (M1 1.22). */
    fun tableFile(documentId: DocumentId, pageId: PageId): File =
        File(pageDir(documentId, pageId), "table.json")

    /** A page's OCR result, kept as a file because a page's words can be large (ARD §7.2). */
    fun ocrFile(documentId: DocumentId, pageId: PageId): File =
        File(pageDir(documentId, pageId), "ocr.json")

    /** A version snapshot's manifest. */
    fun versionFile(documentId: DocumentId, versionId: VersionId): File =
        File(File(documentDir(documentId), "versions"), "${versionId.value}.json")

    /** Where a PDF tool writes its result before the result replaces [pdfOriginal]. It sits beside that file, so the rename stays on one volume. */
    fun pdfWorkFile(documentId: DocumentId): File = File(documentDir(documentId), PDF_WORK_NAME)

    /** A version snapshot of a PDF document: a copy of its file as it was before a change (FR-PDF-008). */
    fun pdfVersionFile(documentId: DocumentId, versionId: VersionId): File =
        File(File(documentDir(documentId), "versions"), "${versionId.value}.pdf")

    /**
     * Copies [source] to [target], or moves it when [keepSource] is false, and returns the target's size. The copy is streamed and
     * flushed to storage before it is renamed over [target], so the target is the old file or the whole new one: PDFs can be
     * large, and a half-copied file must never replace a good one (FR-PDF-008).
     */
    suspend fun adoptPdf(source: File, target: File, keepSource: Boolean): OsResult<Long> =
        withContext(dispatchers.io) {
            runCatching {
                // A file the caller hands over (a tool's result, beside the original) is renamed into place when it can be: one atomic step
                // and no copy of a PDF that can be hundreds of megabytes. Otherwise it is copied as below.
                if (!keepSource && moveIntoPlace(source, target)) {
                    target.length()
                } else {
                    writeThrough(target) { temp ->
                        source.inputStream().use { input ->
                            FileOutputStream(temp).use { output ->
                                input.copyTo(output)
                                output.flush()
                                output.fd.sync()
                            }
                        }
                    }
                    if (!keepSource) source.delete()
                    target.length()
                }
            }.fold(
                onSuccess = { OsResult.success(it) },
                onFailure = { throwable -> throwable.toOsErrorResult() },
            )
        }

    /** The export cache entry for a spec hash (ARD §13.1). */
    fun exportFile(specHash: String, extension: String): File =
        File(exportRoot, "${specHash.sanitised()}.$extension")

    /** The only directory `FileProvider` exposes, for sharing an export (ARD §7.3). */
    fun sharedFile(name: String): File = File(sharedRoot, name)

    /** The absolute path of the file [name] in the share folder, for an engine that writes to a path (M2 6.2). */
    fun sharedPath(name: String): String = sharedFile(name).absolutePath

    /** Writes [bytes] to the share folder as [name] and returns the file's absolute path (M2 6.2). */
    suspend fun writeShared(name: String, bytes: ByteArray): OsResult<String> {
        // writeAtomically answers with the content's SHA-256; the caller needs the path (a share of the hash crashed the app).
        val file = sharedFile(name)
        return writeAtomically(file, bytes).map { file.absolutePath }
    }

    /** Writes the stream [source] to the share folder as [name] and returns the file's absolute path (M2 6.2). */
    suspend fun writeSharedStream(name: String, source: InputStream): OsResult<String> {
        val file = sharedFile(name)
        return writeAtomically(file, source).map { file.absolutePath }
    }

    /**
     * The bytes of the file at [path], when it is a file of at most [maxBytes]; null when it is missing, larger, or unreadable. A caller that
     * reads a file the person chose, or one an engine wrote, reads it here (M2 6.2).
     */
    suspend fun readBytesAt(path: String, maxBytes: Long): ByteArray? = withContext(dispatchers.io) {
        val file = File(path)
        if (!file.isFile || file.length() > maxBytes) null else runCatching { file.readBytes() }.getOrNull()
    }

    /**
     * Writes [bytes] to [target] atomically and returns the file's SHA-256, so the caller gets the
     * render cache key without reading the file back (ARD §7.4).
     */
    suspend fun writeAtomically(target: File, bytes: ByteArray): OsResult<String> =
        withContext(dispatchers.io) {
            runCatching {
                writeThrough(target) { temp ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    FileOutputStream(temp).use { stream ->
                        digest.update(bytes)
                        stream.write(bytes)
                        stream.flush()
                        stream.fd.sync()
                    }
                    digest.digest().toHex()
                }
            }.fold(
                onSuccess = { OsResult.success(it) },
                onFailure = { throwable -> throwable.toOsErrorResult() },
            )
        }

    /**
     * Streams [source] into [target] atomically and returns the file's SHA-256.
     *
     * Captures are streamed rather than held in memory: a 12 MP JPEG is several megabytes and a
     * 50-page batch would otherwise exhaust the heap (ARD §8 "memory"). [source] is closed when the write ends, whether it
     * succeeds or not, so no caller can leave a stream open: a camera frame or a picked file is released here (A14-013).
     */
    suspend fun writeAtomically(target: File, source: InputStream): OsResult<String> =
        withContext(dispatchers.io) {
            runCatching {
                source.use { input ->
                    writeThrough(target) { temp ->
                        val digest = MessageDigest.getInstance("SHA-256")
                        FileOutputStream(temp).use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                digest.update(buffer, 0, read)
                                output.write(buffer, 0, read)
                            }
                            output.flush()
                            output.fd.sync()
                        }
                        digest.digest().toHex()
                    }
                }
            }.fold(
                onSuccess = { OsResult.success(it) },
                onFailure = { throwable -> throwable.toOsErrorResult() },
            )
        }

    /**
     * Runs [write] into a scratch file beside [target] and commits that file over [target]. A write that fails part-way (a full disk,
     * a stream that breaks) takes its scratch file with it: a partial copy is otherwise kept until the start-up sweep, and while it
     * is there it fills the space the next write needs.
     */
    private fun <T> writeThrough(target: File, write: (temp: File) -> T): T {
        target.parentFile?.mkdirs()
        val temp = temporaryFor(target)
        var committed = false
        try {
            val result = write(temp)
            commit(temp, target)
            syncDirectory(target.parentFile)
            committed = true
            return result
        } finally {
            if (!committed) temp.delete()
        }
    }

    /**
     * A scratch file beside [target] that no other write is using.
     *
     * Two renders of one page can run at once (the pipeline's worker and a person opening the page), and they write the same
     * target. With one shared scratch name the second would truncate the first's half-written bytes and both would commit a
     * damaged file or fail; with a name of its own each writes its own copy and the last rename wins whole. The suffix stays
     * `.tmp`, which is what the start-up sweep looks for.
     */
    private fun temporaryFor(target: File): File =
        File(target.parentFile, "${target.name}.${java.util.UUID.randomUUID().toString().take(UNIQUE_CHARS)}.tmp")

    /** Writes text atomically; used by OCR results, version manifests and recipes. */
    suspend fun writeText(target: File, text: String): OsResult<String> =
        writeAtomically(target, text.toByteArray(Charsets.UTF_8))

    /** Reads a text file, or [OsError.NotFound] when it is absent or unreadable. */
    suspend fun readText(file: File): OsResult<String> = withContext(dispatchers.io) {
        runCatching {
            if (!file.exists()) throw java.io.FileNotFoundException(file.name)
            file.readText(Charsets.UTF_8)
        }.fold(
            onSuccess = { OsResult.success(it) },
            onFailure = { OsResult.failure(OsError.NotFound) },
        )
    }

    /** Reads a page's recipe JSON. */
    suspend fun readRecipe(documentId: DocumentId, pageId: PageId): String? =
        readText(File(pageDir(documentId, pageId), "recipe.json")).getOrNull()

    /** Writes a page's recipe JSON atomically. */
    suspend fun writeRecipe(documentId: DocumentId, pageId: PageId, json: String): OsResult<String> =
        writeText(File(pageDir(documentId, pageId), "recipe.json"), json)

    /** SHA-256 of a file's current bytes, or an empty string when it cannot be read. */
    suspend fun hashOf(file: File): String = withContext(dispatchers.io) {
        runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
            }
            digest.digest().toHex()
        }.getOrDefault("")
    }

    /** Deletes a page's whole directory; the files, not just the row (ARD §7.5). */
    suspend fun deletePage(documentId: DocumentId, pageId: PageId): Unit = withContext(dispatchers.io) {
        pageDir(documentId, pageId).deleteRecursively()
    }

    /** Deletes a document's whole directory, including its versions and page files. */
    suspend fun deleteDocument(documentId: DocumentId): Unit = withContext(dispatchers.io) {
        documentDir(documentId).deleteRecursively()
    }

    /** Removes a document's cached renders and thumbnails but keeps originals and recipes. */
    suspend fun clearRenderCache(documentId: DocumentId): Unit = withContext(dispatchers.io) {
        documentDir(documentId).walkTopDown()
            .filter { it.isFile && (StorageClassifier.isRenderName(it.name) || isThumbName(it.name)) }
            .forEach { it.delete() }
    }

    /** Bytes actually used by a document on disk. */
    suspend fun documentSize(documentId: DocumentId): Long = withContext(dispatchers.io) {
        documentDir(documentId).walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /** Total bytes used by the library. */
    suspend fun librarySize(): Long = withContext(dispatchers.io) {
        docsRoot.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /** Every document directory, for the orphan cleanup (ARD §7.5). */
    suspend fun documentDirectories(): List<File> = withContext(dispatchers.io) {
        if (!docsRoot.exists()) emptyList() else docsRoot.listFiles().orEmpty().filter { it.isDirectory }
    }

    /**
     * Removes `*.tmp` leftovers from a previous crash, in the library, the share folder and the export cache, and the PDF work copy a
     * killed PDF tool left beside a document's file; returns how many were removed. A scratch file written in the last
     * [TEMP_GRACE_MILLIS] is left alone: the sweep runs at startup, beside workers that may already be writing, and taking a live
     * write's scratch file out from under it fails that write.
     */
    suspend fun sweepTempFiles(): Int = withContext(dispatchers.io) {
        val now = System.currentTimeMillis()
        val cutoff = now - TEMP_GRACE_MILLIS
        val leftovers = listOf(docsRoot, sharedRoot, exportRoot).filter { it.exists() }.sumOf { root ->
            root.walkTopDown()
                .filter { it.isFile && (it.name.endsWith(".tmp") || it.name == PDF_WORK_NAME) && it.lastModified() < cutoff }
                .toList()
                .count { it.delete() }
        }
        leftovers + sweepSharedCopies(now - SHARED_COPY_MAX_AGE_MILLIS)
    }

    /**
     * Removes the named copies made for a share (an invoice, a ledger, a claim pack, an ID photo) that were written before [cutoffMillis].
     * A share copy has no row and no owner: once the share sheet has handed it over, nothing in the app reads it again, and without this
     * the copies build up in the shared folder for ever. Returns how many were removed.
     */
    private fun sweepSharedCopies(cutoffMillis: Long): Int {
        if (!sharedRoot.isDirectory) return 0
        return sharedRoot.walkTopDown()
            .filter { it.isFile && it.lastModified() < cutoffMillis }
            .toList()
            .count { it.delete() }
    }

    /**
     * Clears the disposable export cache, folders included, and returns the bytes it freed. A JPG export is a folder of pages, and share
     * copies are folders too; a plain delete leaves a non-empty folder in place while Storage still counts it.
     *
     * Not cleared: live work. A LAN transfer keeps its session in `transfer` and serves the files it shares from `transfer-share`, and a
     * signature capture waits in `signatures` until it is kept. An entry with a file written in the last [TEMP_GRACE_MILLIS] is left too,
     * since a share made a moment ago may still be read by the app it was handed to.
     */
    suspend fun clearExportCache(): Long = withContext(dispatchers.io) {
        val cutoff = System.currentTimeMillis() - TEMP_GRACE_MILLIS
        exportRoot.listFiles().orEmpty()
            .filterNot { it.name in LIVE_EXPORT_FOLDERS }
            .filterNot { entry -> entry.walkTopDown().any { it.isFile && it.lastModified() >= cutoff } }
            .sumOf { entry ->
                val before = if (entry.isFile) entry.length() else StorageClassifier.bytesIn(entry)
                entry.deleteRecursively()
                val after = if (entry.isFile) entry.length() else StorageClassifier.bytesIn(entry)
                (before - after).coerceAtLeast(0L)
            }
    }

    /**
     * Removes the cached exports of one document: the files and folders under the export cache whose names start with its id, as
     * export names do (`<documentId>_<key>`). A purged document's exports must not stay readable in the cache after it is gone.
     */
    suspend fun deleteExportsOf(documentId: DocumentId): Unit = withContext(dispatchers.io) {
        val prefix = "${documentId.value.sanitised()}_"
        exportRoot.listFiles { file -> file.name.startsWith(prefix) }?.forEach { it.deleteRecursively() }
    }

    /**
     * Removes the cached exports of documents that no longer exist, and returns how many went. A scan returned to another app by
     * URI is purged without its export, since the caller may still be reading it; this startup sweep is where that export goes.
     * Only names that start with a document id (`d` and sixteen id characters, then `_`) are looked at, so kit exports, share
     * copies and transfer sessions are left alone. The cache is listed before [knownIds] is read, so an export made in between
     * belongs to a document that is in the ids.
     */
    suspend fun sweepOrphanExports(knownIds: suspend () -> Set<String>): Int = withContext(dispatchers.io) {
        val candidates = exportRoot.listFiles().orEmpty().filter { file ->
            '_' in file.name && DOCUMENT_ID.matches(file.name.substringBefore('_'))
        }
        if (candidates.isEmpty()) return@withContext 0
        val known = knownIds()
        candidates.filter { it.name.substringBefore('_') !in known }.count { it.deleteRecursively() }
    }

    /** The page folders inside a document's folder, for the sweep of folders no page row points at (ARD §7.5). */
    suspend fun pageDirectories(documentId: DocumentId): List<File> = withContext(dispatchers.io) {
        File(documentDir(documentId), "pages").listFiles().orEmpty().filter { it.isDirectory }
    }

    /** The version manifests a scan document keeps (the `.json` snapshots, not a PDF document's `.pdf` copies). */
    fun versionManifests(documentId: DocumentId): List<File> =
        File(documentDir(documentId), "versions").listFiles { file -> file.isFile && file.name.endsWith(".json") }.orEmpty().toList()

    /**
     * Deletes a page's cached full renders other than [keep], and returns the bytes freed. A render is named by its recipe, so each
     * edit leaves the last one behind; only the current one is ever read again. The live preview, its base and the filter swatches
     * (`render_live_*`, `render_livebase_*`, `render_swatch_*`) are kept: their owner prunes them by their own keys, and so is any
     * sidecar named after [keep]. A partial render (`partial-render_*`) is superseded by a full render of the page, so it goes too;
     * otherwise each failing edit would leave its partial behind for good. A render still being written (`*.tmp`) is left alone.
     */
    suspend fun pruneRenders(documentId: DocumentId, pageId: PageId, keep: File): Long = withContext(dispatchers.io) {
        pageDir(documentId, pageId).listFiles().orEmpty()
            .filter { file ->
                // A file named after [keep] (its `.auto` label) belongs to it and stays.
                file.isFile && StorageClassifier.isRenderName(file.name) && !file.name.startsWith(keep.name) &&
                    KEPT_RENDER_FAMILIES.none { family -> file.name.startsWith(family) }
            }
            .sumOf { file ->
                val size = file.length()
                if (file.delete()) size else 0L
            }
    }

    /** The file a voice note's recording is kept in, under its document's own folder (FR-LIB-014). */
    fun voiceNoteFile(documentId: DocumentId, noteId: String): File =
        File(File(documentDir(documentId), "notes"), "$noteId.m4a")

    /** The bytes one document takes on disk, by kind (FR-LIB-013). */
    suspend fun breakdownOf(documentId: DocumentId): StorageBreakdown = withContext(dispatchers.io) {
        StorageClassifier.tally(documentDir(documentId))
    }

    /** The bytes the whole library and the export cache take, by kind (FR-LIB-013). */
    suspend fun libraryBreakdown(): StorageBreakdown = withContext(dispatchers.io) {
        val documents = documentDirectories().fold(StorageBreakdown.Empty) { acc, dir ->
            acc + StorageClassifier.tally(dir)
        }
        documents + StorageBreakdown(exportBytes = StorageClassifier.bytesIn(exportRoot))
    }

    /**
     * Deletes the render-cache files of one document and keeps its thumbnails, which the library's cards read. Returns the bytes
     * freed. Renders are made again on the next view, so nothing is lost.
     */
    suspend fun clearRenders(documentId: DocumentId): Long = withContext(dispatchers.io) {
        documentDir(documentId).walkTopDown()
            .filter { StorageClassifier.isRenderCache(it) }
            .sumOf { file ->
                val size = file.length()
                if (file.delete()) size else 0L
            }
    }

    /** Deletes one file by its path, if it exists. Returns true when a file was removed. */
    suspend fun deleteFile(path: String): Boolean = withContext(dispatchers.io) {
        File(path).let { it.isFile && it.delete() }
    }

    /**
     * Forces a committed rename's directory entry to storage. Without it a power cut can bring back the old name while a row written
     * after the rename names the new file. A device that refuses to open a directory for this keeps the rename as durable as it makes
     * it, and nothing is lost by carrying on, so a failure here is ignored.
     */
    private fun syncDirectory(directory: File?) {
        if (directory == null) return
        runCatching {
            java.nio.channels.FileChannel.open(directory.toPath(), java.nio.file.StandardOpenOption.READ).use { it.force(true) }
        }
    }

    /**
     * Renames [source] over [target] as one atomic step when both are on one volume. False when that is not possible (another volume, or
     * a filesystem with no atomic move), and the caller copies instead; the source is untouched in that case.
     */
    private fun moveIntoPlace(source: File, target: File): Boolean {
        target.parentFile?.mkdirs()
        return try {
            java.nio.file.Files.move(source.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            syncDirectory(target.parentFile)
            true
        } catch (_: IOException) {
            false
        } catch (_: UnsupportedOperationException) {
            false
        }
    }

    private fun commit(temp: File, target: File) {
        // A move that replaces what is there in one step, which is what a rename does on Android and what `renameTo` does
        // not do everywhere: two writers committing to one target must each leave a whole file, never a gap between a
        // delete and a rename for the other to fall into.
        for (attempt in 0 until COMMIT_ATTEMPTS) {
            try {
                java.nio.file.Files.move(temp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                return
            } catch (_: UnsupportedOperationException) {
                // The filesystem has no atomic move: the plain rename below is all there is, and asking again changes nothing.
                break
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                // The same answer for a move between two stores: no retry can make it atomic.
                break
            } catch (_: java.nio.file.NoSuchFileException) {
                // The scratch file is gone; no retry can bring it back. The check below fails the write without touching the target.
                break
            } catch (_: IOException) {
                // Another writer is replacing the same file at this instant (Windows refuses a second replace while the
                // first is in flight). Android's rename does not, so this is a pause that is almost never taken.
                Thread.sleep((attempt + 1) * COMMIT_PAUSE_MILLIS)
            }
        }
        if (temp.renameTo(target)) return
        // The scratch file is gone (the startup sweep took it, or it was never written): there is nothing to put in place, and
        // deleting the target below would destroy the good file it already holds.
        if (!temp.exists()) throw IOException("The scratch file for ${target.name} is gone")
        // Some filesystems refuse a rename over an existing file. The old file is moved aside first, not deleted, so a rename that
        // still fails puts it back: the target is never left empty by a failed commit.
        val aside = File(target.parentFile, "${target.name}.${java.util.UUID.randomUUID().toString().take(UNIQUE_CHARS)}.old")
        val movedAside = target.exists() && target.renameTo(aside)
        if (temp.renameTo(target)) {
            aside.delete()
            return
        }
        if (movedAside) aside.renameTo(target)
        temp.delete()
        throw IOException("Could not commit ${target.name}")
    }

    private fun String.sanitised(): String = replace(Regex("[^A-Za-z0-9._-]"), "_").take(96)
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

private fun Throwable.toOsErrorResult(): OsResult<Nothing> = when (this) {
    is IOException -> {
        val message = message.orEmpty()
        if (message.contains("ENOSPC", true) || message.contains("No space left", true)) {
            OsResult.failure(OsError.StorageFull)
        } else {
            OsResult.failure(OsError.Failed("error_io", this))
        }
    }

    else -> {
        OsResult.failure(OsError.Failed("error_unexpected", this))
    }
}

/** Characters of a random id that make a scratch file's name its own. */
private const val UNIQUE_CHARS = 8

/** The name of a PDF document's work copy (see [FileStore.pdfWorkFile]). */
private const val PDF_WORK_NAME = "original.pdf.work"

private const val COMMIT_ATTEMPTS = 12
private const val COMMIT_PAUSE_MILLIS = 3L

/** How old a scratch file must be before the startup sweep removes it: a write in flight is far younger. */
private const val TEMP_GRACE_MILLIS = 2L * 60 * 1000

/** How long a named share copy is kept: a day is long after the share sheet has taken it, and short enough that copies do not pile up. */
private const val SHARED_COPY_MAX_AGE_MILLIS = 24L * 60 * 60 * 1000

/**
 * Folders in the export cache that are live work, not copies: `transfer` (TransferViewModel.SESSION_FOLDER), `transfer-share`
 * (TransferViewModel.SHARE_FOLDER) and `signatures` (SignatureSheets CAPTURE_FOLDER, `export/signatures`).
 */
private val LIVE_EXPORT_FOLDERS = setOf("transfer", "transfer-share", "signatures")

/** A document id as `Ids.document()` makes it, the first part of an export's name (`<documentId>_<key>`). */
private val DOCUMENT_ID = Regex("d[0-9A-Z]{16}")

/** The render-cache families [FileStore.pruneRenders] leaves to their owner. */
private val KEPT_RENDER_FAMILIES = listOf("render_live_", "render_livebase_", "render_swatch_")

/** True for a page's thumbnail file, whichever revision it carries (see [FileStore.thumbFile]). */
fun isThumbName(name: String): Boolean = name == "thumb.webp" || (name.startsWith("thumb_") && name.endsWith(".webp"))

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.versions

import java.io.File
import java.io.IOException
import java.util.UUID

/** The version rows: one row per saved version, with the path of its file. */
interface VersionStore {
    suspend fun list(documentId: String): List<VersionRecord>

    suspend fun get(versionId: String): StoredVersion?

    suspend fun insert(version: VersionRecord, path: String)

    suspend fun delete(versionId: String)

    /** The ids of every document that has at least one version. */
    suspend fun documentIds(): List<String>

    /**
     * The bytes every version takes together. The default adds the rows up one document at a time; [RoomVersionStore] answers it with one
     * query, so the Settings total does not read every version row.
     */
    suspend fun totalBytes(): Long = documentIds().sumOf { id -> list(id).sumOf { it.sizeBytes } }
}

/** A version row together with the file it points at. */
data class StoredVersion(val record: VersionRecord, val path: String)

/** The version files, the document's current file, and a scan document's current page list (its manifest). */
interface VersionFiles {
    /** Where the snapshot [versionId] of [documentId], of [kind], is kept. */
    fun versionFile(documentId: String, versionId: String, kind: String): File

    /** The document's current file, or null when the document has none. */
    fun currentFile(documentId: String): File?

    /** A scratch file beside the document's file, for a restore to be written into before it is adopted. */
    fun workFile(documentId: String): File

    /** Copies the document's current file to [target]. False when that fails. */
    suspend fun copy(documentId: String, target: File): Boolean

    /** Makes [source] the document's current file, with [pageCount] pages. False when that fails. */
    suspend fun adopt(documentId: String, source: File, pageCount: Int): Boolean

    /** The current page list of a scan document, as the JSON the snapshot keeps; null when there is no such document. */
    suspend fun currentManifest(documentId: String): String?

    /** Makes [manifest] the page list of a scan document again. False when that fails. */
    suspend fun applyManifest(documentId: String, manifest: String): Boolean

    /** Writes [text] to [target]. False when that fails. */
    suspend fun writeText(target: File, text: String): Boolean

    /** The text of [file], or null when it cannot be read. */
    suspend fun readText(file: File): String?

    /** Removes a snapshot's file. A missing file is not an error. */
    suspend fun remove(path: String)
}

/** What a retention sweep removed: how many versions, and the bytes they took. */
data class RetentionSweep(val removed: Int, val bytesFreed: Long)

/**
 * The one versioning service (FR-LIB-012, phase 5.5). Every change that destroys what a document held is preceded by a snapshot:
 * a PDF's file ([snapshotPdf]) or a scan document's page list ([snapshotManifest]). Page edits, compression, signing, annotation
 * saves, content edits and deletions all go through here. The History screen lists, restores and deletes versions here, and the
 * retention policy is applied after every new snapshot.
 *
 * A restore is itself a change, so it takes a snapshot of the current state (tool `restore`) before it replaces it. A restore that
 * fails leaves the current state as it was.
 */
class DocumentVersions(
    private val store: VersionStore,
    private val files: VersionFiles,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /**
     * The retention policy the app keeps (phase 5.5, the retention setting). Applied after every snapshot that is not given its own
     * [RetentionPolicy], so the setting governs every version the app makes. Null leaves the versions alone.
     */
    var retentionSource: (suspend () -> RetentionPolicy)? = null

    /**
     * Keeps a copy of a PDF document's current file, named for [tool] (the change about to be made), and returns the new version's id.
     * Null when there is no file to keep or the copy fails; the caller must not make its change then.
     */
    suspend fun snapshotPdf(documentId: String, tool: String, retention: RetentionPolicy? = null): String? {
        val current = files.currentFile(documentId)?.takeIf { it.isFile } ?: return null
        return snapshotWith(documentId, tool, KIND_PDF, retention) { target -> files.copy(documentId, target) && current.isFile }
    }

    /**
     * Keeps the page list of a scan document as it is now, and returns the new version's id. Null when the document has no page list
     * or the write fails.
     */
    suspend fun snapshotManifest(documentId: String, tool: String, retention: RetentionPolicy? = null): String? {
        val manifest = files.currentManifest(documentId) ?: return null
        return snapshotWith(documentId, tool, KIND_MANIFEST, retention) { target -> files.writeText(target, manifest) }
    }

    private suspend fun snapshotWith(
        documentId: String,
        tool: String,
        kind: String,
        retention: RetentionPolicy?,
        write: suspend (File) -> Boolean,
    ): String? {
        if (tool.isBlank()) return null
        val versionId = UUID.randomUUID().toString()
        val target = files.versionFile(documentId, versionId, kind)
        target.parentFile?.mkdirs()
        if (!write(target) || !target.isFile) return null
        store.insert(
            VersionRecord(
                id = versionId,
                documentId = documentId,
                tool = tool,
                createdAt = now(),
                sizeBytes = target.length(),
                kind = kind,
            ),
            target.absolutePath,
        )
        (retention ?: retentionSource?.invoke())?.let { applyRetention(documentId, it) }
        return versionId
    }

    /** The document's versions, newest first. */
    suspend fun list(documentId: String): List<VersionRecord> = store.list(documentId).sortedByDescending { it.createdAt }

    /** The bytes the document's versions take: the storage cost the retention setting shows. */
    suspend fun storageCost(documentId: String): Long = RetentionPolicy.storageCost(store.list(documentId))

    /** The ids of the documents that have versions. */
    suspend fun documentIds(): List<String> = store.documentIds()

    /** The bytes every document's versions take together: the total the retention setting shows. */
    suspend fun totalStorageCost(): Long = store.totalBytes()

    /** The file a version keeps, or null when the version is unknown or its file is gone. Read by the History preview. */
    suspend fun fileOf(versionId: String): File? = store.get(versionId)?.let { File(it.path) }?.takeIf { it.isFile }

    /**
     * Applies [policy] to every document's versions, the way "free space now" does. Returns how many versions were removed and the
     * bytes they took.
     */
    suspend fun sweep(policy: RetentionPolicy): RetentionSweep {
        var removed = 0
        var freed = 0L
        for (documentId in documentIds()) {
            for (victim in policy.victims(store.list(documentId), now())) {
                freed += victim.sizeBytes
                delete(victim.id)
                removed++
            }
        }
        return RetentionSweep(removed, freed)
    }

    /**
     * Makes version [versionId] the document's current state again. For a PDF, [pageCount] reads the page count of the restored file.
     * Returns false, leaving the current state as it is, when the version is unknown or any step fails. The state being replaced is
     * kept first as a `restore` version, so the restore can be undone.
     */
    suspend fun restore(documentId: String, versionId: String, pageCount: suspend (File) -> Int?): Boolean {
        val stored = store.get(versionId)?.takeIf { it.record.documentId == documentId } ?: return false
        val source = File(stored.path)
        if (!source.isFile) return false
        return when (stored.record.kind) {
            KIND_MANIFEST -> restoreManifest(documentId, source)
            else -> restorePdf(documentId, source, pageCount)
        }
    }

    private suspend fun restorePdf(documentId: String, source: File, pageCount: suspend (File) -> Int?): Boolean {
        val work = files.workFile(documentId)
        val staged = try {
            work.parentFile?.mkdirs()
            source.copyTo(work, overwrite = true)
            true
        } catch (failure: IOException) {
            false
        }
        if (!staged) return false
        val pages = pageCount(work) ?: run {
            work.delete()
            return false
        }
        // The state being replaced is kept first. When that copy cannot be written the restore stops here, because adopting the
        // old file would leave no way back. A document with no current file has nothing to keep, so it is not blocked.
        val hasCurrent = files.currentFile(documentId)?.isFile == true
        if (hasCurrent && snapshotPdf(documentId, TOOL_RESTORE) == null) {
            work.delete()
            return false
        }
        val adopted = files.adopt(documentId, work, pages)
        work.delete()
        return adopted
    }

    private suspend fun restoreManifest(documentId: String, source: File): Boolean {
        val manifest = files.readText(source) ?: return false
        if (files.currentManifest(documentId) == null) return false
        // Without the copy of the state being replaced, the restore would have no way back: it does not go ahead.
        if (snapshotManifest(documentId, TOOL_RESTORE) == null) return false
        return files.applyManifest(documentId, manifest)
    }

    /** Removes one version: its row, and its file. */
    suspend fun delete(versionId: String) {
        val stored = store.get(versionId) ?: return
        store.delete(versionId)
        files.remove(stored.path)
    }

    /** Removes the versions the policy does not keep for [documentId]. Returns how many were removed. */
    suspend fun applyRetention(documentId: String, policy: RetentionPolicy): Int {
        val victims = policy.victims(store.list(documentId), now())
        victims.forEach { delete(it.id) }
        return victims.size
    }

    companion object {
        /** A PDF document's file. */
        const val KIND_PDF: String = "pdf"

        /** A scan document's page list. */
        const val KIND_MANIFEST: String = "manifest"

        /** The tool name a restore is recorded under. */
        const val TOOL_RESTORE: String = "restore"
    }
}

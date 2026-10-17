// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.versions

import java.io.File
import java.io.IOException
import java.util.UUID

/** The version rows: one row per saved version, with the path of its file. */
interface VersionStore {
    suspend fun list(documentId: String): List<VersionRecord>

    suspend fun get(versionId: String): StoredVersion?

    suspend fun insert(version: VersionRecord, path: String)

    suspend fun delete(versionId: String)
}

/** A version row together with the file it points at. */
data class StoredVersion(val record: VersionRecord, val path: String)

/** The version files and the document's current file. */
interface VersionFiles {
    /** Where the snapshot [versionId] of [documentId] is kept. */
    fun versionFile(documentId: String, versionId: String): File

    /** The document's current file, or null when the document has none. */
    fun currentFile(documentId: String): File?

    /** A scratch file beside the document's file, for a restore to be written into before it is adopted. */
    fun workFile(documentId: String): File

    /** Copies the document's current file to [target]. False when that fails. */
    suspend fun copy(documentId: String, target: File): Boolean

    /** Makes [source] the document's current file, with [pageCount] pages. False when that fails. */
    suspend fun adopt(documentId: String, source: File, pageCount: Int): Boolean

    /** The page count of [file], or null when it cannot be read as a PDF. */
    suspend fun pageCount(file: File): Int?

    /** Removes a snapshot's file. A missing file is not an error. */
    suspend fun remove(path: String)
}

/**
 * The one versioning service (FR-LIB-012, phase 5.5). Every change that destroys what a document held goes through
 * [snapshot] first: page edits, compression, signing, annotation saves and content edits. The History screen lists, previews
 * (through the file), restores and deletes versions here, and the retention policy is applied here after every new snapshot.
 *
 * A restore is itself a change, so it takes a snapshot of the current file (tool `restore`) before it replaces it, and the result
 * is a new version rather than a rewind of the history. A restore that fails leaves the current file as it was.
 */
class DocumentVersions(
    private val store: VersionStore,
    private val files: VersionFiles,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /**
     * Keeps a copy of the document's current file, named for [tool] (the change about to be made), and returns the new version's id.
     * Null when there is no file to keep or the copy fails; the caller must not make its change then.
     */
    suspend fun snapshot(documentId: String, tool: String, retention: RetentionPolicy? = null): String? {
        if (tool.isBlank()) return null
        files.currentFile(documentId)?.takeIf { it.isFile } ?: return null
        val versionId = UUID.randomUUID().toString()
        val target = files.versionFile(documentId, versionId)
        if (!files.copy(documentId, target)) return null
        store.insert(
            VersionRecord(
                id = versionId,
                documentId = documentId,
                tool = tool,
                createdAt = now(),
                sizeBytes = target.length(),
            ),
            target.absolutePath,
        )
        retention?.let { applyRetention(documentId, it) }
        return versionId
    }

    /** The document's versions, newest first. */
    suspend fun list(documentId: String): List<VersionRecord> = store.list(documentId).sortedByDescending { it.createdAt }

    /** The bytes the document's versions take, for the storage cost the retention setting shows. */
    suspend fun storageCost(documentId: String): Long = RetentionPolicy.storageCost(store.list(documentId))

    /**
     * Makes version [versionId] the document's current file. Returns false, leaving the file as it is, when the version is unknown or
     * any step fails. On success the file that was replaced is kept as a `restore` version, so the restore can be undone.
     */
    suspend fun restore(documentId: String, versionId: String): Boolean {
        val stored = store.get(versionId)?.takeIf { it.record.documentId == documentId } ?: return false
        val source = File(stored.path)
        if (!source.isFile) return false
        val work = files.workFile(documentId)
        val staged = try {
            source.copyTo(work, overwrite = true)
            true
        } catch (failure: IOException) {
            false
        }
        if (!staged) return false
        val pages = files.pageCount(work) ?: run {
            work.delete()
            return false
        }
        snapshot(documentId, TOOL_RESTORE)
        val adopted = files.adopt(documentId, work, pages)
        work.delete()
        return adopted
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
        /** The tool name a restore is recorded under. */
        const val TOOL_RESTORE: String = "restore"
    }
}

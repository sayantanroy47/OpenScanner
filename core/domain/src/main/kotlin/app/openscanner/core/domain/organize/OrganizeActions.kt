// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.domain.organize

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.data.folder.FolderContents
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.data.tag.TagRepository
import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportSpec
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.Tag
import app.openscanner.core.model.TagId
import kotlinx.coroutines.withContext

/**
 * One finished bulk action and the way back from it (FR-LIB-004: every bulk action has one undo).
 *
 * @param documentCount how many documents the action touched, for the snackbar's words.
 * @param reverse puts back exactly what the action changed. Calling it twice is harmless: each write it makes is a set, not a toggle.
 */
class OrganizeUndo(
    val documentCount: Int,
    private val reverse: suspend () -> Unit,
) {
    suspend fun undo() = reverse()

    /** Both of [parts] as one undo: the later one is taken back first, so each part sees the state it made. */
    companion object {
        fun combined(parts: List<OrganizeUndo>, documentCount: Int): OrganizeUndo =
            OrganizeUndo(documentCount) { parts.asReversed().forEach { it.undo() } }
    }
}

/**
 * The organising use cases (M2 phase 2.1, FR-LIB-002, FR-LIB-004): folders, tags, colour labels, pins, and the bulk actions over
 * a selection of documents. ViewModels call these; the undo of each one is built here, next to the write it reverses, so the two
 * cannot drift apart.
 */
class OrganizeActions(
    private val documents: DocumentRepository,
    private val folders: FolderRepository,
    private val tags: TagRepository,
    private val exports: ExportDocument,
    private val dispatchers: AppDispatchers,
) {
    // ---------------------------------------------------------------- folders

    suspend fun createFolder(name: String, parent: FolderId?): OsResult<Folder> = folders.create(name, parent)

    suspend fun renameFolder(id: FolderId, name: String): OsResult<Unit> = folders.rename(id, name)

    /** Moves a folder under [parent] (null for the top level). Refused when that would put it inside itself. */
    suspend fun moveFolder(id: FolderId, parent: FolderId?): OsResult<Unit> = folders.move(id, parent)

    /**
     * Deletes [id], dealing with what is in it as [contents] says. The undo puts the folder, its subfolders' places and every
     * document back as they were, and restores what was trashed.
     */
    suspend fun deleteFolder(id: FolderId, contents: FolderContents): OsResult<OrganizeUndo> =
        folders.remove(id, contents).map { removal ->
            OrganizeUndo(removal.documentCount) { folders.restore(removal) }
        }

    // ---------------------------------------------------------------- tags

    suspend fun createTag(name: String): OsResult<Tag> = tags.create(name)

    suspend fun renameTag(id: TagId, name: String): OsResult<Unit> = tags.rename(id, name)

    /** Deletes a tag from every document. The undo gives it back with its documents. */
    suspend fun deleteTag(id: TagId): OsResult<OrganizeUndo> = tags.remove(id).map { removal ->
        OrganizeUndo(0) { tags.restoreRemoved(removal) }
    }

    /** Gives every document in [ids] every tag in [tagIds]. The undo removes exactly the tags this added. */
    suspend fun tagDocuments(ids: List<DocumentId>, tagIds: List<TagId>): OsResult<OrganizeUndo> =
        tags.assign(ids, tagIds).map { change -> OrganizeUndo(change.documentCount) { tags.undo(change) } }

    /** Takes [tagIds] off every document in [ids]. The undo puts back exactly the links it removed. */
    suspend fun untagDocuments(ids: List<DocumentId>, tagIds: List<TagId>): OsResult<OrganizeUndo> =
        tags.unassign(ids, tagIds).map { change -> OrganizeUndo(change.documentCount) { tags.undo(change) } }

    // ---------------------------------------------------------------- documents

    /** Puts [ids] in [folder] (null for the top level). The undo puts each back in the folder it was in. */
    suspend fun moveDocuments(ids: List<DocumentId>, folder: FolderId?): OsResult<OrganizeUndo> {
        if (ids.isEmpty()) return OsResult.success(OrganizeUndo(0) {})
        if (folder != null && folders.folder(folder) == null) return OsResult.failure(OsError.NotFound)
        val before = documents.labelsOf(ids)
        return documents.moveToFolder(ids, folder).map {
            OrganizeUndo(before.size) { documents.restoreLabels(before) }
        }
    }

    /** Pins or unpins [ids]. The undo sets each back to what it was. */
    suspend fun setPinned(ids: List<DocumentId>, pinned: Boolean): OsResult<OrganizeUndo> {
        if (ids.isEmpty()) return OsResult.success(OrganizeUndo(0) {})
        val before = documents.labelsOf(ids)
        return documents.setPinnedAll(ids, pinned).map {
            OrganizeUndo(before.size) { documents.restoreLabels(before) }
        }
    }

    /** Gives [ids] a colour label, or clears it for null. The undo sets each back to its own colour. */
    suspend fun setColor(ids: List<DocumentId>, color: DocumentColor?): OsResult<OrganizeUndo> {
        if (ids.isEmpty()) return OsResult.success(OrganizeUndo(0) {})
        val before = documents.labelsOf(ids)
        return documents.setColorAll(ids, color).map {
            OrganizeUndo(before.size) { documents.restoreLabels(before) }
        }
    }

    /**
     * Exports each document in [ids] as [spec] and returns the files, in the order given, for the share sheet (FR-LIB-004 share
     * and export). The undo removes the copies this made from the export cache: nothing the person already saved elsewhere is touched.
     */
    suspend fun exportDocuments(ids: List<DocumentId>, spec: ExportSpec): OsResult<BulkExport> =
        withContext(dispatchers.io) {
            if (ids.isEmpty()) return@withContext OsResult.failure(OsError.NotFound)
            val artifacts = ArrayList<ExportArtifact>(ids.size)
            for (id in ids) {
                val document = documents.document(id) ?: return@withContext OsResult.failure(OsError.NotFound)
                val artifact = exports.export(document, spec).getOrNull()
                    ?: return@withContext OsResult.failure(OsError.Failed("error_export"))
                artifacts += artifact
            }
            OsResult.success(
                BulkExport(
                    artifacts = artifacts.toList(),
                    // Each document's copies are removed by its own id; a call for the first document alone left the others behind
                    // (sendto-destinations #20).
                    undo = OrganizeUndo(artifacts.size) { ids.forEach { exports.invalidate(it) } },
                ),
            )
        }
}

/** What a bulk export produced: the files to hand to the share sheet, and the way to remove them again. */
class BulkExport internal constructor(
    val artifacts: List<ExportArtifact>,
    val undo: OrganizeUndo,
)

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.core.data.folder

import app.openscanner.core.common.AppDispatchers
import app.openscanner.core.common.OsError
import app.openscanner.core.common.OsResult
import app.openscanner.core.common.catchingUnlessCancelled
import app.openscanner.core.data.document.DocumentLabels
import app.openscanner.core.database.DocumentDao
import app.openscanner.core.database.FolderDao
import app.openscanner.core.database.FolderEntity
import app.openscanner.core.database.FolderRow
import app.openscanner.core.model.DocumentColor
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.Ids
import app.openscanner.core.model.NameSortKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock
import kotlin.time.Instant

/** What "delete a folder" does with what is in it (FR-LIB-002). The UI asks; there is no default. */
enum class FolderContents {
    /** The documents and subfolders move up one level, into the folder the removed one sat in. Nothing is trashed. */
    KEEP,

    /** Every live document in the folder and below is trashed, and the folders go. Restoring is the trash's restore, and undo. */
    TRASH,
}

/**
 * What a folder removal took, enough for [FolderRepository.restore] to put it all back (FR-LIB-002, undo).
 *
 * Fields are read by the repository only; the domain layer keeps the value and passes it back.
 */
class FolderRemoval internal constructor(
    /** The removed folder rows, parents before children, so they can be written back in this order. */
    internal val folders: List<FolderEntity>,
    /** Subfolders whose parent was the removed folder and which were moved up (KEEP only). */
    internal val reparented: List<String>,
    /** The documents whose folder changed, with the folder they were in. */
    internal val documents: List<DocumentLabels>,
    /** The documents that were trashed (TRASH only). */
    internal val trashed: List<DocumentId>,
    /** The removed folder's name, for the undo snackbar. */
    val name: String,
    /** How the contents were handled. */
    val contents: FolderContents,
) {
    /** How many documents changed folder or were trashed; the snackbar's count. */
    val documentCount: Int get() = if (contents == FolderContents.TRASH) trashed.size else documents.size

    /** How many folders went. */
    val folderCount: Int get() = folders.size
}

/**
 * The folder tree (FR-LIB-002).
 *
 * Only this class writes the `folder` table, so the two stay consistent: a removal clears the folder from every document that
 * pointed at it in the same call. A removal is one `@Transaction` in the folder DAO (A14b-011), so it lands whole or not at all:
 * the documents, the subfolders and the folder row change together, and a failure part-way rolls every write back.
 *
 * Names are unique among the folders in one parent, compared without regard to case. The tree never contains a cycle: a folder
 * cannot be moved into itself or into anything below it.
 */
class FolderRepository(
    private val folders: FolderDao,
    private val documents: DocumentDao,
    private val dispatchers: AppDispatchers,
    /** The wall clock; a test passes a fixed one. */
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /** The folders directly inside [parent] (null for the top level), with their own document counts. */
    fun observeChildren(parent: FolderId?): Flow<List<Folder>> =
        folders.observeChildren(parent?.value).map { rows -> rows.map(FolderRow::toDomain) }

    /** Every folder, by name: the folder picker and the search filter draw the tree from it. */
    fun observeAll(): Flow<List<Folder>> = folders.observeAll().map { rows -> rows.map(FolderRow::toDomain) }

    suspend fun folder(id: FolderId): Folder? = withContext(dispatchers.io) {
        folders.byId(id.value)?.toDomain()
    }

    /** The folders from the top level down to [id], inclusive. Empty for null, which is the top level itself. */
    suspend fun breadcrumb(id: FolderId?): List<Folder> = withContext(dispatchers.io) {
        val chain = ArrayList<Folder>()
        var cursor = id?.value
        while (cursor != null && chain.size < MAX_DEPTH) {
            val row = folders.byId(cursor) ?: break
            chain += row.toDomain()
            cursor = row.parentId
        }
        chain.asReversed().toList()
    }

    /** [folder] and every folder below it: the set a search narrowed to a folder covers (FR-LIB-007). */
    suspend fun folderAndDescendants(folder: FolderId): List<FolderId> = withContext(dispatchers.io) {
        val root = folders.byId(folder.value) ?: return@withContext emptyList()
        subtreeOf(root).map { FolderId(it.id) }
    }

    /** Creates a folder in [parent] (null for the top level). A name already used by a sibling is refused. */
    suspend fun create(name: String, parent: FolderId?, color: DocumentColor? = null): OsResult<Folder> =
        withContext(dispatchers.io) {
            nameWrites.withLock {
                val clean = name.trim()
                if (clean.isEmpty()) return@withContext OsResult.failure(OsError.Failed("error_folder_name_empty"))
                if (parent != null && folders.byId(parent.value) == null) return@withContext OsResult.failure(OsError.NotFound)
                if (siblingNamed(parent, clean, except = null)) {
                    return@withContext OsResult.failure(OsError.Failed("error_folder_exists"))
                }
                catchingUnlessCancelled {
                    val stamp = now()
                    val row = FolderEntity(
                        id = Ids.folder().value,
                        parentId = parent?.value,
                        name = clean,
                        color = color?.name,
                        createdAt = stamp,
                        updatedAt = stamp,
                    )
                    folders.insert(row)
                    row.toDomain()
                }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_folder_create", it)) })
            }
        }

    suspend fun rename(id: FolderId, name: String): OsResult<Unit> = withContext(dispatchers.io) {
        nameWrites.withLock {
            val row = folders.byId(id.value) ?: return@withContext OsResult.failure(OsError.NotFound)
            val clean = name.trim()
            if (clean.isEmpty()) return@withContext OsResult.failure(OsError.Failed("error_folder_name_empty"))
            if (siblingNamed(row.parentId?.let(::FolderId), clean, except = id)) {
                return@withContext OsResult.failure(OsError.Failed("error_folder_exists"))
            }
            // Name, sort key and time only (R14a-016): a whole-row write would put back a parent or colour changed since the read.
            catchingUnlessCancelled { folders.rename(id.value, clean, NameSortKey.of(clean), now()) }
                .fold(
                    { changed -> if (changed == 0) OsResult.failure(OsError.NotFound) else OsResult.success(Unit) },
                    { OsResult.failure(OsError.Failed("error_folder_rename", it)) },
                )
        }
    }

    suspend fun setColor(id: FolderId, color: DocumentColor?): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled { folders.setColor(id.value, color?.name, now()) }
            .fold(
                { changed -> if (changed == 0) OsResult.failure(OsError.NotFound) else OsResult.success(Unit) },
                { OsResult.failure(OsError.Failed("error_folder_color", it)) },
            )
    }

    /**
     * Moves [id] into [parent] (null for the top level). Refused when [parent] is [id] itself or one of its descendants,
     * because that would make the folder its own ancestor, and when a sibling already has the name.
     */
    suspend fun move(id: FolderId, parent: FolderId?): OsResult<Unit> = withContext(dispatchers.io) {
        nameWrites.withLock {
            val row = folders.byId(id.value) ?: return@withContext OsResult.failure(OsError.NotFound)
            if (parent != null) {
                if (folders.byId(parent.value) == null) return@withContext OsResult.failure(OsError.NotFound)
                if (isSameOrAncestorOf(ancestor = id, of = parent)) {
                    return@withContext OsResult.failure(OsError.Failed("error_folder_cycle"))
                }
            }
            if (siblingNamed(parent, row.name, except = id)) {
                return@withContext OsResult.failure(OsError.Failed("error_folder_exists"))
            }
            catchingUnlessCancelled { folders.setParent(id.value, parent?.value) }
                .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_folder_move", it)) })
        }
    }

    /**
     * Serialises the sibling-name check with the write that follows it (R14a-016), so two creates, renames or moves in one process
     * cannot both pass the check and leave two siblings with one name.
     */
    private val nameWrites = Mutex()

    /**
     * Removes [id] and deals with what is in it as [contents] says. The returned [FolderRemoval] is what [restore] needs.
     */
    suspend fun remove(id: FolderId, contents: FolderContents): OsResult<FolderRemoval> = withContext(dispatchers.io) {
        val root = folders.byId(id.value) ?: return@withContext OsResult.failure(OsError.NotFound)
        // Moving the subfolders up must not leave two siblings with one name, which the tree forbids. The removed folder
        // itself is not a clash: it is going.
        if (contents == FolderContents.KEEP) {
            val parent = root.parentId?.let(::FolderId)
            val clash = folders.children(root.id).any { child -> siblingNamed(parent, child.name, except = id) }
            if (clash) return@withContext OsResult.failure(OsError.Failed("error_folder_exists"))
        }
        catchingUnlessCancelled {
            when (contents) {
                FolderContents.KEEP -> removeKeeping(root)
                FolderContents.TRASH -> removeTrashing(root)
            }
        }.fold({ OsResult.success(it) }, { OsResult.failure(OsError.Failed("error_folder_delete", it)) })
    }

    /** Puts back what [remove] took: the folders, their subfolders' places, each document's folder, and anything that was trashed. */
    suspend fun restore(removal: FolderRemoval): OsResult<Unit> = withContext(dispatchers.io) {
        catchingUnlessCancelled { restoreRows(removal) }
            .fold({ OsResult.success(Unit) }, { OsResult.failure(OsError.Failed("error_folder_restore", it)) })
    }

    /** The writes of [restore], also used to take back a removal that failed part-way. */
    private suspend fun restoreRows(removal: FolderRemoval) {
        // A folder already there (a removal that failed before deleting it, or a restore tried again) is not written twice: the
        // insert would fail on its id, and the rest of the restore with it.
        removal.folders.forEach { folder -> if (folders.byId(folder.id) == null) folders.insert(folder) }
        val root = removal.folders.first().id
        removal.reparented.forEach { child -> folders.setParent(child, root) }
        removal.documents.groupBy { it.folder }.forEach { (folder, rows) ->
            documents.setFolder(rows.map { it.id.value }, folder?.value)
        }
        removal.trashed.forEach { documents.setTrashed(it.value, null, now()) }
    }

    // ---------------------------------------------------------------- helpers

    private suspend fun removeKeeping(root: FolderEntity): FolderRemoval {
        val parent = root.parentId
        val children = folders.children(root.id)
        val inside = documents.idsInFolders(listOf(root.id))
        val labels = labelsOf(inside)
        val removal = FolderRemoval(
            folders = listOf(root),
            reparented = children.map { it.id },
            documents = labels,
            trashed = emptyList(),
            name = root.name,
            contents = FolderContents.KEEP,
        )
        // One transaction in the folder DAO: the documents, the subfolders and the folder itself move or go together (A14b-011).
        folders.removeKeeping(root.id, parent, children.map { it.id }) {
            if (inside.isNotEmpty()) documents.setFolder(inside, parent)
        }
        return removal
    }

    private suspend fun removeTrashing(root: FolderEntity): FolderRemoval {
        val subtree = subtreeOf(root)
        val ids = subtree.map { it.id }
        val inside = documents.idsInFolders(ids)
        val labels = labelsOf(inside)
        val live = documents.liveIdsInFolders(ids)
        val stamp = now()
        val removal = FolderRemoval(
            folders = subtree,
            reparented = emptyList(),
            documents = labels,
            trashed = live.map(::DocumentId),
            name = root.name,
            contents = FolderContents.TRASH,
        )
        // One transaction in the folder DAO, leaves first, so no row is removed while a child still names it (A14b-011).
        folders.removeTrashing(subtree.asReversed().map { it.id }) {
            live.forEach { documents.setTrashed(it, stamp, stamp) }
            if (inside.isNotEmpty()) documents.setFolder(inside, null)
        }
        return removal
    }

    /** The folder and every folder below it, parents before children (breadth first). */
    private suspend fun subtreeOf(root: FolderEntity): List<FolderEntity> {
        val out = mutableListOf(root)
        var frontier = listOf(root)
        while (frontier.isNotEmpty() && out.size < MAX_FOLDERS) {
            frontier = frontier.flatMap { folders.children(it.id) }
            out += frontier
        }
        return out
    }

    private suspend fun labelsOf(ids: List<String>): List<DocumentLabels> =
        if (ids.isEmpty()) {
            emptyList()
        } else {
            documents.labelsOf(ids).map { row ->
                DocumentLabels(
                    id = DocumentId(row.id),
                    folder = row.folderId?.let(::FolderId),
                    color = row.color?.let { name -> catchingUnlessCancelled { DocumentColor.valueOf(name) }.getOrNull() },
                    pinned = row.pinned,
                )
            }
        }

    /** Whether [ancestor] is [of] itself or sits above it in the tree. */
    private suspend fun isSameOrAncestorOf(ancestor: FolderId, of: FolderId): Boolean {
        var cursor: String? = of.value
        var steps = 0
        while (cursor != null && steps++ < MAX_DEPTH) {
            if (cursor == ancestor.value) return true
            cursor = folders.byId(cursor)?.parentId
        }
        return false
    }

    /** Whether a folder other than [except] already has [name] under [parent], ignoring case. */
    private suspend fun siblingNamed(parent: FolderId?, name: String, except: FolderId?): Boolean =
        folders.children(parent?.value).any { sibling ->
            sibling.id != except?.value && sibling.name.equals(name, ignoreCase = true)
        }

    private companion object {
        /** A tree this deep is not a tree a person made; the bound only stops a corrupt one from looping. */
        const val MAX_DEPTH = 64

        /** The most folders one removal will walk, for the same reason. */
        const val MAX_FOLDERS = 10_000
    }
}

private fun FolderRow.toDomain(): Folder = Folder(
    id = FolderId(id),
    parentId = parentId?.let(::FolderId),
    name = name,
    color = color?.let { catchingUnlessCancelled { DocumentColor.valueOf(it) }.getOrNull() },
    documentCount = documentCount,
    createdAt = Instant.fromEpochMilliseconds(createdAt),
    updatedAt = Instant.fromEpochMilliseconds(updatedAt),
)

private fun FolderEntity.toDomain(): Folder = Folder(
    id = FolderId(id),
    parentId = parentId?.let(::FolderId),
    name = name,
    color = color?.let { catchingUnlessCancelled { DocumentColor.valueOf(it) }.getOrNull() },
    createdAt = Instant.fromEpochMilliseconds(createdAt),
    updatedAt = Instant.fromEpochMilliseconds(updatedAt),
)

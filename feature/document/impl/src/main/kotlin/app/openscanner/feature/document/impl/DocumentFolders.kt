// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import app.openscanner.core.common.OsResult
import app.openscanner.core.data.folder.FolderRepository
import app.openscanner.core.domain.organize.OrganizeActions
import app.openscanner.core.domain.organize.OrganizeUndo
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow

/**
 * "Move to folder" from a document's overflow (Milestone R, R.fix1).
 *
 * The move is the Library selection's own: [OrganizeActions.moveDocuments] writes the folder and returns the undo that puts the document
 * back where it was, so the two screens cannot disagree about what a move does. The folders are the library's, read through the same
 * repository the Library's folder picker uses.
 */
@Inject
class DocumentFolders(
    private val organize: OrganizeActions,
    private val folders: FolderRepository,
) {
    /** Every folder in the library, in no particular order; the picker arranges them as a tree. */
    fun observeFolders(): Flow<List<Folder>> = folders.observeAll()

    /** Puts [document] in [folder], or at the top level for null. The undo puts it back in the folder it was in. */
    suspend fun move(document: DocumentId, folder: FolderId?): OsResult<OrganizeUndo> =
        organize.moveDocuments(listOf(document), folder)

    /** A new folder at the top level, which the picker then moves the document into. */
    suspend fun createFolder(name: String): OsResult<Folder> = organize.createFolder(name, parent = null)
}

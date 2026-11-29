// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.UndoHost
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.organize.OrganizeUndo
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import kotlinx.coroutines.launch

/** One folder as the picker lists it: the folder, and how deep it sits in the tree. */
internal data class FolderRow(val folder: Folder, val depth: Int)

/**
 * The library's folders as a tree, each folder under its parent and every level in name order (Milestone R, R.fix1). A folder is listed
 * once, so a tree that somehow names itself as its own parent cannot make the walk run forever. Pure, so a test states the order.
 */
internal fun flattenFolderTree(folders: List<Folder>): List<FolderRow> {
    val out = mutableListOf<FolderRow>()
    val seen = mutableSetOf<FolderId>()
    fun visit(parent: FolderId?, depth: Int) {
        folders
            .filter { it.parentId == parent }
            .sortedBy { it.name.lowercase() }
            .forEach { folder ->
                if (seen.add(folder.id)) {
                    out += FolderRow(folder, depth)
                    visit(folder.id, depth + 1)
                }
            }
    }
    visit(null, 0)
    return out
}

/**
 * The folder picker for "Move to folder" in a document's overflow (Milestone R, R.fix1). It is the Library's picker in shape: the top
 * level when the document is in a folder, then the folders as a tree, with the folder it already sits in left out. "New folder" asks
 * for a name and moves the document into the folder it makes.
 */
@Composable
internal fun MoveToFolderSheet(
    folders: List<Folder>,
    current: FolderId?,
    onPick: (FolderId?) -> Unit,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var naming by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    // Worked out once per list of folders, not on every keystroke in the new folder's name (this sheet recomposes as the name changes).
    val rows = remember(folders) { flattenFolderTree(folders) }
    OsBottomSheet(onDismiss = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text(
                text = stringResource(R.string.os_feature_document_impl_move_folder_title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            if (current != null) {
                OsListRow(
                    title = stringResource(R.string.os_feature_document_impl_move_folder_top),
                    // The row's 16 dp inset and these 4 line it up with the title at 20.
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    onClick = { onPick(null) },
                )
            }
            rows.forEach { row ->
                if (row.folder.id == current) return@forEach
                OsListRow(
                    title = row.folder.name,
                    subtitle = pluralStringResource(
                        R.plurals.os_feature_document_impl_folder_documents,
                        row.folder.documentCount,
                        row.folder.documentCount,
                    ),
                    modifier = Modifier.fillMaxWidth().padding(start = (4 + row.depth * 16).dp, end = 4.dp),
                    onClick = { onPick(row.folder.id) },
                )
            }
            if (naming) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.os_feature_document_impl_move_folder_name_hint)) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                )
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_document_impl_move_folder_create),
                    onClick = { onCreate(name.trim()) },
                    enabled = name.isNotBlank(),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                )
            } else {
                OsListRow(
                    title = stringResource(R.string.os_feature_document_impl_move_folder_new),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    onClick = { naming = true },
                )
            }
        }
    }
}

/**
 * The picker wired to the document (Milestone R, R.fix1): a pick, or a new folder, moves the document through [DocumentFolders], which is
 * the Library's own move. The picker closes at once; the snackbar says where the document went and offers Undo, which puts it back where
 * it was. A move that fails says so, and the document stays where it was.
 */
@Composable
internal fun MoveToFolderHost(
    documentId: DocumentId,
    current: FolderId?,
    documentFolders: DocumentFolders,
    undoHost: UndoHost?,
    onDone: () -> Unit,
) {
    val folders by documentFolders.observeFolders().collectAsStateWithLifecycle(initialValue = emptyList())
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val undoLabel = resources.getString(app.openscanner.core.ui.R.string.os_core_ui_action_undo)

    // Closes the picker, then says where the document went, or that it did not move.
    fun settle(undo: OrganizeUndo?, where: String?, madeFolder: Boolean = false) {
        onDone()
        if (undo == null) {
            // A folder made just before a failed move stays in the Library, so the message says it was made.
            val failed = if (madeFolder) {
                R.string.os_feature_document_impl_move_folder_made_not_moved
            } else {
                R.string.os_feature_document_impl_move_folder_failed
            }
            undoHost?.show(resources.getString(failed))
        } else {
            val message = if (where == null) {
                resources.getString(R.string.os_feature_document_impl_moved_to_top)
            } else {
                resources.getString(R.string.os_feature_document_impl_moved_to, where)
            }
            undoHost?.showUndo(message, undoLabel) { undo.undo() }
        }
    }

    MoveToFolderSheet(
        folders = folders,
        current = current,
        onPick = { folder ->
            scope.launch {
                val undo = documentFolders.move(documentId, folder).getOrNull()
                settle(undo, folders.firstOrNull { it.id == folder }?.name)
            }
        },
        onCreate = { name ->
            scope.launch {
                val created = documentFolders.createFolder(name).getOrNull()
                val undo = created?.let { documentFolders.move(documentId, it.id).getOrNull() }
                settle(undo, created?.name, madeFolder = created != null)
            }
        },
        onDismiss = onDone,
    )
}

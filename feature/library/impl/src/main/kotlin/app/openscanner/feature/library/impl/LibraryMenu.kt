// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openscanner.core.common.OsDates
import app.openscanner.core.designsystem.component.OsBottomSheet
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.AppType
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.model.ExternalPdf
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId

/**
 * The library's menu (Milestone R, R.5): a bottom sheet with the storage line on top, then four tiles (Import, Trash with its count,
 * From other apps with its count, and Select), then the folders of the folder being shown with New folder, and the list toggle.
 * Everything that is not a document lives here, so the desk's top is the title, search and this menu.
 */
@Composable
internal fun LibraryMenuSheet(
    storage: String?,
    trashCount: Int,
    outsideCount: Int,
    folders: List<Folder>,
    grid: Boolean,
    onImport: () -> Unit,
    onTrash: () -> Unit,
    onOutside: () -> Unit,
    onSelect: () -> Unit,
    onOpenFolder: (FolderId) -> Unit,
    onRenameFolder: (Folder) -> Unit,
    onDeleteFolder: (Folder) -> Unit,
    onMoveFolder: (Folder) -> Unit,
    onNewFolder: () -> Unit,
    onToggleLayout: () -> Unit,
    onDismiss: () -> Unit,
) {
    OsBottomSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.os_feature_library_impl_menu_title),
        subtitle = storage,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MenuTile(
                title = stringResource(R.string.os_feature_library_impl_import_action),
                subtitle = stringResource(R.string.os_feature_library_impl_menu_import_subtitle),
                onClick = onImport,
                modifier = Modifier.weight(1f),
            )
            MenuTile(
                title = stringResource(R.string.os_feature_library_impl_menu_trash),
                subtitle = pluralStringResource(R.plurals.os_feature_library_impl_menu_trash_count, trashCount, trashCount),
                onClick = onTrash,
                modifier = Modifier.weight(1f),
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MenuTile(
                title = stringResource(R.string.os_feature_library_impl_menu_outside),
                subtitle = pluralStringResource(R.plurals.os_feature_library_impl_menu_outside_count, outsideCount, outsideCount),
                onClick = onOutside,
                modifier = Modifier.weight(1f),
            )
            MenuTile(
                title = stringResource(R.string.os_feature_library_impl_menu_select),
                subtitle = null,
                onClick = onSelect,
                modifier = Modifier.weight(1f),
            )
        }
        Text(
            text = stringResource(R.string.os_feature_library_impl_menu_folders),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(top = 4.dp),
        )
        folders.forEach { folder ->
            val count = pluralStringResource(
                R.plurals.os_feature_library_impl_folder_documents,
                folder.documentCount,
                folder.documentCount,
            )
            // Rename and delete sit on the row beside the name, so a folder is changed without opening it first.
            MenuRow(
                label = folder.name,
                subtitle = count,
                onClick = { onOpenFolder(folder.id) },
                trailing = {
                    OsIconButton(
                        icon = OsIcons.Edit,
                        contentDescription = stringResource(R.string.os_feature_library_impl_cd_rename_folder, folder.name),
                        onClick = { onRenameFolder(folder) },
                    )
                    OsTextButton(
                        text = stringResource(R.string.os_feature_library_impl_move_action),
                        onClick = { onMoveFolder(folder) },
                    )
                    OsIconButton(
                        icon = OsIcons.Delete,
                        contentDescription = stringResource(R.string.os_feature_library_impl_cd_delete_folder, folder.name),
                        onClick = { onDeleteFolder(folder) },
                    )
                },
            )
        }
        MenuRow(
            label = stringResource(R.string.os_feature_library_impl_new_folder),
            subtitle = null,
            onClick = onNewFolder,
        )
        MenuRow(
            label = stringResource(
                if (grid) R.string.os_feature_library_impl_menu_show_list else R.string.os_feature_library_impl_menu_show_grid,
            ),
            subtitle = null,
            onClick = onToggleLayout,
        )
    }
}

/**
 * The files other apps shared with OpenScanner to be read (Milestone R, R.5): a name, when it was last opened, whether it will open
 * again, and a way to take it off the list. A tap opens it in the viewer. The name is the file's own, never the storage path.
 */
@Composable
internal fun OutsideSheet(
    recent: List<ExternalPdf>,
    onOpen: (String) -> Unit,
    onForget: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    OsBottomSheet(
        onDismiss = onDismiss,
        title = stringResource(R.string.os_feature_library_impl_outside_sheet_title),
    ) {
        if (recent.isEmpty()) {
            Text(
                text = stringResource(R.string.os_feature_library_impl_outside_none),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        recent.forEach { file ->
            OutsideRow(file = file, onOpen = onOpen, onForget = onForget)
        }
    }
}

/** One tile of the library menu: a name and, when there is a count, the count under it. Each is at least 48 dp tall. */
@Composable
private fun MenuTile(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .heightIn(min = 64.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(OsTheme.colors.field)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = title,
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall.tabular(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * One line of the library menu: a name, with an optional count, at least 48 dp tall. [trailing] holds the row's own buttons, which
 * take their taps before the row does.
 */
@Composable
private fun MenuRow(
    label: String,
    subtitle: String?,
    onClick: () -> Unit,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (subtitle != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                text = subtitle,
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall.tabular(),
                maxLines = 1,
            )
        }
        trailing?.invoke(this)
    }
}

/** One outside file: its display name, when it was last opened, whether it will open again, and a way off the list. */
@Composable
private fun OutsideRow(
    file: ExternalPdf,
    onOpen: (String) -> Unit,
    onForget: (String) -> Unit,
) {
    // The day and clock time the library's other lines use ("Oct 26, 4:57 PM"), not the platform's own medium date.
    val opened = remember(file.lastOpened) { OsDates.dayMonthClock(OsDates.at(file.lastOpened)) }
    val name = outsideDisplayName(file.displayName)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = { onOpen(file.uri) })
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                style = AppType.pageCounter,
                color = OsTheme.colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.os_feature_library_impl_outside_last_opened, opened),
                style = AppType.pageCounter,
                color = OsTheme.colors.inkMuted,
                maxLines = 1,
            )
            Text(
                text = stringResource(
                    if (file.readPersisted) {
                        R.string.os_feature_library_impl_outside_kept
                    } else {
                        R.string.os_feature_library_impl_outside_not_kept
                    },
                ),
                style = AppType.pageCounter,
                color = OsTheme.colors.inkMuted,
                maxLines = 1,
            )
        }
        OsIconButton(
            icon = OsIcons.Close,
            contentDescription = stringResource(R.string.os_feature_library_impl_outside_remove_named, name),
            onClick = { onForget(file.uri) },
        )
    }
}

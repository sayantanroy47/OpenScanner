// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.motion.pressScale
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.domain.export.ExportArtifact
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.LibrarySort
import app.openscanner.core.ui.PageThumbnail
import java.io.File

/**
 * The line of folders above the grid: the library, then each folder down to the one being shown (FR-LIB-002). Each crumb is a
 * button of at least 48 dp, and the last one, where the person is, says so to a screen reader and is not a button.
 */
@Composable
internal fun Breadcrumb(crumbs: List<Folder>, onOpen: (FolderId?) -> Unit) {
    val rootLabel = stringResource(R.string.os_feature_library_impl_breadcrumb_root)
    Row(
        Modifier
            .fillMaxWidth()
            .semantics { contentDescription = rootLabel }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OsTextButton(
            text = rootLabel,
            color = OsTheme.colors.inkMuted,
            onClick = { onOpen(null) },
        )
        crumbs.forEachIndexed { index, folder ->
            Icon(
                imageVector = OsIcons.ChevronRight,
                contentDescription = null,
                tint = OsTheme.colors.inkFaint,
                modifier = Modifier.size(16.dp),
            )
            val last = index == crumbs.lastIndex
            if (last) {
                Text(
                    text = folder.name,
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
            } else {
                OsTextButton(
                    text = folder.name,
                    color = OsTheme.colors.inkMuted,
                    onClick = { onOpen(folder.id) },
                )
            }
        }
    }
}

/**
 * The row of controls over the list: the sort and filter sheet (with a count of what is narrowing the list), the layout switch,
 * and New folder. Every control is at least 48 dp.
 */
@Composable
internal fun ToolbarRow(
    sort: LibrarySort,
    filterCount: Int,
    grid: Boolean,
    onSortAndFilter: () -> Unit,
    onLayout: (LibraryLayout) -> Unit,
    onNewFolder: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OsChip(
            text = if (filterCount > 0) {
                stringResource(R.string.os_feature_library_impl_sort_and_filter_count, filterCount)
            } else {
                stringResource(R.string.os_feature_library_impl_sort_and_filter)
            },
            selected = filterCount > 0,
            onClick = onSortAndFilter,
            leading = OsIcons.Sliders,
        )
        Text(
            text = stringResource(sort.key.labelRes()),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodySmall,
            // Two lines: on a 360 dp phone the label has about 60 dp beside the chip and the buttons, and one line cut
            // "Date modified" to "Date m…". Two lines of this size still fit the row's 48 dp.
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        OsIconButton(
            icon = OsIcons.Add,
            contentDescription = stringResource(R.string.os_feature_library_impl_new_folder),
            onClick = onNewFolder,
            tint = OsTheme.colors.inkMuted,
        )
        OsIconButton(
            icon = if (grid) OsIcons.ListView else OsIcons.Grid,
            contentDescription = stringResource(
                if (grid) R.string.os_feature_library_impl_layout_to_list else R.string.os_feature_library_impl_layout_to_grid,
            ),
            onClick = { onLayout(if (grid) LibraryLayout.LIST else LibraryLayout.GRID) },
            tint = OsTheme.colors.inkMuted,
        )
    }
}

/**
 * A folder as a tile in the grid: its name and how many documents sit in it. A tap opens it; a long press offers Rename and
 * Delete, so the grid carries no per-tile buttons.
 */
@Composable
internal fun FolderTile(
    folder: Folder,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember { MutableInteractionSource() }
    var menuOpen by remember { mutableStateOf(false) }
    val count = pluralStringResource(
        R.plurals.os_feature_library_impl_folder_documents,
        folder.documentCount,
        folder.documentCount,
    )
    val description = stringResource(R.string.os_feature_library_impl_cd_folder, folder.name, count)
    Box(modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(64.dp)
                .pressScale(interaction)
                .clip(RoundedCornerShape(16.dp))
                .background(OsTheme.colors.field)
                .combinedClickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onLongClickLabel = stringResource(R.string.os_feature_library_impl_folder_menu),
                    onLongClick = { menuOpen = true },
                    onClick = onOpen,
                )
                .semantics { contentDescription = description }
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = OsIcons.Folder,
                contentDescription = null,
                tint = OsTheme.colors.inkMuted,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = folder.name,
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = count,
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    maxLines = 1,
                )
            }
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.os_feature_library_impl_rename_folder)) },
                onClick = {
                    menuOpen = false
                    onRename()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.os_feature_library_impl_delete_folder)) },
                onClick = {
                    menuOpen = false
                    onDelete()
                },
            )
        }
    }
}

/**
 * The pinned documents, in their own row above the grid (FR-LIB-002). Each is a small stack; a tap opens it, and a long press
 * chooses it for a bulk action, the same as in the grid.
 */
@Composable
internal fun PinnedRow(
    pinned: List<Document>,
    selected: List<DocumentId>,
    onOpen: (DocumentId) -> Unit,
    onSelect: (DocumentId) -> Unit,
    selecting: Boolean,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = stringResource(R.string.os_feature_library_impl_pinned_title),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.labelLarge,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(items = pinned, key = { it.id.value }, contentType = { "pinned" }) { document ->
                PinnedCard(
                    document = document,
                    selected = document.id in selected,
                    onClick = {
                        if (selecting) onSelect(document.id) else onOpen(document.id)
                    },
                    onLongClick = { onSelect(document.id) },
                )
            }
        }
    }
}

@Composable
private fun PinnedCard(document: Document, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        Modifier
            .width(96.dp)
            .pressScale(interaction)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onLongClickLabel = stringResource(R.string.os_feature_library_impl_select_action),
                onLongClick = onLongClick,
                onClick = onClick,
            )
            .semantics { this.selected = selected },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(120.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(OsTheme.colors.paper),
        ) {
            PageThumbnail(
                path = document.coverThumbPath,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
            )
        }
        Text(
            text = document.title,
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * One document in the list layout (FR-LIB-003): a thumbnail, the title, and the same page-count-and-time line the grid's card shows.
 * A long press chooses it, as in the grid.
 */
@Composable
internal fun DocumentListRow(
    document: Document,
    line: String,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** The documents chosen now, read when a drag starts (FR-UX-014); the row drags out like a card. */
    selection: () -> List<DocumentId> = { emptyList() },
) {
    val interaction = remember { MutableInteractionSource() }
    val selectLabel = stringResource(R.string.os_feature_library_impl_select_action)
    Row(
        modifier
            .fillMaxWidth()
            .height(72.dp)
            .pressScale(interaction)
            .clip(RoundedCornerShape(14.dp))
            .libraryCardDrag(documentId = document.id, title = document.title, selected = selected, selection = selection)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onLongClickLabel = selectLabel,
                onLongClick = onLongClick,
                onClick = onClick,
            )
            .semantics { this.selected = selected }
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(width = 48.dp, height = 60.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(OsTheme.colors.paper)
                .then(if (selected) Modifier.background(OsTheme.colors.ink.copy(alpha = 0.18f)) else Modifier),
        ) {
            PageThumbnail(
                path = document.coverThumbPath,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = document.title,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = line,
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall.tabular(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * What a bulk action can do with the selection (FR-LIB-004): move it, tag it, share it, and the rest in one overflow. A glass bar
 * over the grid, above the dock. Clear comes first, beside the count, as on the document screen.
 */
@Composable
internal fun SelectionBar(
    glass: GlassState,
    count: Int,
    pinnedAll: Boolean,
    canMerge: Boolean,
    onClear: () -> Unit,
    onMove: () -> Unit,
    onTag: () -> Unit,
    onShare: () -> Unit,
    onPin: () -> Unit,
    onColor: () -> Unit,
    onMerge: () -> Unit,
    onTrash: () -> Unit,
    onRecipe: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var overflow by remember { mutableStateOf(false) }
    GlassSurface(state = glass, modifier = modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OsIconButton(
                icon = OsIcons.Close,
                contentDescription = stringResource(R.string.os_feature_library_impl_clear_selection),
                onClick = onClear,
            )
            Text(
                text = pluralStringResource(R.plurals.os_feature_library_impl_selected_count, count, count),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleSmall.tabular(),
                maxLines = 1,
                modifier = Modifier.weight(1f).padding(start = 2.dp),
            )
            OsIconButton(
                icon = OsIcons.Folder,
                contentDescription = stringResource(R.string.os_feature_library_impl_move_action),
                onClick = onMove,
            )
            OsIconButton(
                icon = OsIcons.Tag,
                contentDescription = stringResource(R.string.os_feature_library_impl_tag_action),
                onClick = onTag,
            )
            OsIconButton(
                icon = OsIcons.Share,
                contentDescription = stringResource(R.string.os_feature_library_impl_share_action),
                onClick = onShare,
            )
            Box {
                OsIconButton(
                    icon = OsIcons.More,
                    contentDescription = stringResource(R.string.os_feature_library_impl_more_action),
                    onClick = { overflow = true },
                )
                DropdownMenu(expanded = overflow, onDismissRequest = { overflow = false }) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (pinnedAll) R.string.os_feature_library_impl_unpin_action else R.string.os_feature_library_impl_pin_action,
                                ),
                            )
                        },
                        onClick = {
                            overflow = false
                            onPin()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.os_feature_library_impl_color_action)) },
                        onClick = {
                            overflow = false
                            onColor()
                        },
                    )
                    if (canMerge) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.os_feature_library_impl_merge_action)) },
                            onClick = {
                                overflow = false
                                onMerge()
                            },
                        )
                    }
                    onRecipe?.let { recipe ->
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.os_feature_library_impl_recipe_action)) },
                            onClick = {
                                overflow = false
                                recipe()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_delete),
                                color = OsTheme.colors.error,
                            )
                        },
                        onClick = {
                            overflow = false
                            onTrash()
                        },
                    )
                }
            }
        }
    }
}

/**
 * The share intent for exported files (FR-LIB-004): one file as a plain share, several as a multi-share, each through the app's
 * `FileProvider` with a read grant for that file only. The same rule the send-to feature keeps: a `file://` path is never shared.
 */
internal fun shareIntentFor(context: Context, artifacts: List<ExportArtifact>): Intent {
    val uris = artifacts.map { artifact ->
        FileProvider.getUriForFile(context, context.packageName + FILE_PROVIDER_SUFFIX, File(artifact.path))
    }
    val intent = if (uris.size == 1) {
        Intent(Intent.ACTION_SEND).apply {
            type = artifacts.first().mimeType
            putExtra(Intent.EXTRA_STREAM, uris.first())
        }
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "application/pdf"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
    }
    return intent.apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

private const val FILE_PROVIDER_SUFFIX = ".fileprovider"

/** The share sheet itself, for an intent [shareIntentFor] built. Started from the screen's own context. */
@Composable
internal fun rememberShareStarter(): (List<ExportArtifact>) -> Unit {
    val context = LocalContext.current
    return remember(context) {
        { artifacts: List<ExportArtifact> ->
            context.startActivity(Intent.createChooser(shareIntentFor(context, artifacts), null))
        }
    }
}

// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl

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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.glass.GlassState
import app.openscanner.core.designsystem.glass.GlassSurface
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.motion.pressScale
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Folder
import app.openscanner.core.model.FolderId
import app.openscanner.core.model.LibrarySort
import app.openscanner.core.ui.PageCover
import app.openscanner.core.ui.PageThumbnail

/**
 * The line of folders above the grid: the library, then each folder down to the one being shown (FR-LIB-002). Each crumb is a
 * button of at least 48 dp, and the last one, where the person is, says so to a screen reader and is not a button.
 */
@Composable
internal fun Breadcrumb(crumbs: List<Folder>, onOpen: (FolderId?) -> Unit) {
    val rootLabel = stringResource(R.string.os_feature_library_impl_breadcrumb_root)
    // No label on the row itself: a row label read as the root name, which hid the path from a screen reader. Each crumb speaks for itself.
    Row(
        Modifier
            .fillMaxWidth()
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
                contentScale = PageCover.Scale,
                alignment = PageCover.Place,
            )
            // Drawn over the cover, since a background under it would be hidden by the picture.
            if (selected) SelectionTint(Modifier.fillMaxSize())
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
            .height(80.dp)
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
                .size(width = 52.dp, height = 66.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(OsTheme.colors.paper),
        ) {
            PageThumbnail(
                path = document.coverThumbPath,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = PageCover.Scale,
                alignment = PageCover.Place,
            )
            // Drawn over the cover: a tint under it was hidden by the picture, so a chosen row looked unchosen in the list layout.
            if (selected) SelectionTint(Modifier.fillMaxSize())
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

/** The tint that marks a chosen cover (FR-LIB-004). It is drawn above the picture, so the mark shows on a cover of any colour. */
@Composable
private fun SelectionTint(modifier: Modifier) {
    Box(modifier.background(OsTheme.colors.ink.copy(alpha = 0.18f)))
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
    // Choosing from the menu's Select starts with nothing chosen: the actions wait until something is, rather than doing nothing.
    val actionable = count > 0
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
                // Five 48 dp buttons take most of a phone's width, so at a large font or on a narrow phone the count is cut short here.
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 2.dp),
            )
            OsIconButton(
                icon = OsIcons.Folder,
                contentDescription = stringResource(R.string.os_feature_library_impl_move_action),
                onClick = onMove,
                enabled = actionable,
            )
            OsIconButton(
                icon = OsIcons.Tag,
                contentDescription = stringResource(R.string.os_feature_library_impl_tag_action),
                onClick = onTag,
                enabled = actionable,
            )
            OsIconButton(
                icon = OsIcons.Share,
                contentDescription = stringResource(R.string.os_feature_library_impl_share_action),
                onClick = onShare,
                enabled = actionable,
            )
            Box {
                OsIconButton(
                    icon = OsIcons.More,
                    contentDescription = stringResource(R.string.os_feature_library_impl_more_action),
                    onClick = { overflow = true },
                    enabled = actionable,
                )
                DropdownMenu(expanded = overflow, onDismissRequest = { overflow = false }) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    if (pinnedAll) {
                                        R.string.os_feature_library_impl_unpin_action
                                    } else {
                                        R.string.os_feature_library_impl_pin_action
                                    },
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

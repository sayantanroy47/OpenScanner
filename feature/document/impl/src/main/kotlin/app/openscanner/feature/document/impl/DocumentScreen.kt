// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.document.impl

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.designsystem.component.BadgeTone
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.component.StatusBadge
import app.openscanner.core.designsystem.component.UndoHost
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.document.DocumentActions
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.Page
import app.openscanner.core.model.PageId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.core.ui.processingStateLabel

/**
 * The document screen (FR-EDT-008, FR-LIB-005).
 *
 * A page grid, multi-select page operations with one undo, rotate and reset per page, rename, a
 * details sheet and delete-with-undo. The renderer arrives in Phase 5; until then a page shows its
 * recipe state, which is what makes "re-crop without loss" verifiable later.
 *
 * ## `DocumentSession` is gone (1.1-19 step 5)
 *
 * This screen used to take a `DocumentSession` — an app-scoped holder whose only job was to carry the
 * route's `documentId` to a ViewModel constructor, because Navigation 3 gives each entry a
 * `ViewModelStore` but does not pass route arguments to a constructor. **Assisted injection replaces it
 * exactly:** the id now travels in `CreationExtras` under [DocumentViewModel.DOCUMENT_ID], and a
 * `CreationExtras` value is per-creation by construction. The holder existed to work around a gap that
 * `assistedMetroViewModel` does not have, so keeping it would have been a second way to do one thing.
 *
 * The screen also no longer receives a repository or an actions object; the ViewModel is injected.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentScreen(
    documentId: DocumentId,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onShare: () -> Unit = {},
    undoHost: UndoHost? = null,
) {
    val viewModel = osAssistedViewModel<DocumentViewModel>(
        key = "document-${documentId.value}",
        extras = documentId.asCreationExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()

    // The plural for a deleted-page count is resolved from these resources rather than from a
    // composable call, because the count is known only when the selection bar reports it. It is
    // `LocalResources` and not `LocalContext.current.resources` so that a configuration change
    // invalidates the reader and the quantity string cannot go stale (LocalContextResourcesRead).
    val resources = LocalResources.current
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    var pendingUndo by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pendingUndo) {
        val message = pendingUndo ?: return@LaunchedEffect
        undoHost?.showUndo(message, undoLabel) { viewModel.onAction(DocumentAction.UndoDelete) }
        pendingUndo = null
    }

    OsScreen(
        title = state.document?.title ?: stringResource(R.string.os_feature_document_impl_title),
        subtitle = if (state.pages.isNotEmpty()) {
            stringResource(
                R.string.os_feature_document_impl_page_of,
                state.currentPageIndex + 1,
                state.pages.size,
            )
        } else {
            null
        },
        modifier = modifier,
        trailing = {
            OsIconButton(
                icon = Icons.Filled.Share,
                contentDescription = stringResource(
                    app.openscanner.core.ui.R.string.os_core_ui_action_share,
                ),
                onClick = onShare,
            )
            OsIconButton(
                icon = Icons.Filled.Info,
                contentDescription = stringResource(R.string.os_feature_document_impl_cd_details),
                onClick = { viewModel.onAction(DocumentAction.ToggleDetails) },
            )
        },
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            SelectionBar(state = state, onAction = viewModel::onAction) { count ->
                pendingUndo = resources.getQuantityString(
                    R.plurals.os_feature_document_impl_pages_deleted,
                    count,
                    count,
                )
            }

            if (state.pages.isEmpty() && !state.loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_document_impl_empty_title),
                        message = stringResource(R.string.os_feature_document_impl_empty_message),
                    )
                }
            } else {
                PageGrid(
                    pages = state.pages,
                    selected = state.selected,
                    onToggle = { viewModel.onAction(DocumentAction.ToggleSelection(it)) },
                    onMove = { pageId, delta ->
                        viewModel.onAction(DocumentAction.MovePage(pageId, delta))
                    },
                    onRotate = { pageId -> viewModel.onAction(DocumentAction.RotatePage(pageId, 90)) },
                    onReset = { pageId -> viewModel.onAction(DocumentAction.ResetPage(pageId)) },
                )
            }
        }
    }

    if (state.detailsVisible) {
        state.document?.let { document ->
            DetailsSheet(
                document = document,
                onRename = { viewModel.onAction(DocumentAction.ShowRename) },
                onDelete = {
                    viewModel.onAction(DocumentAction.TrashDocument)
                    viewModel.onAction(DocumentAction.DismissDetails)
                    onBack()
                },
                onDismiss = { viewModel.onAction(DocumentAction.DismissDetails) },
            )
        }
    }

    if (state.renameVisible) {
        state.document?.let { document ->
            RenameSheet(
                initial = document.title,
                onConfirm = { viewModel.onAction(DocumentAction.Rename(it)) },
                onDismiss = { viewModel.onAction(DocumentAction.DismissRename) },
            )
        }
    }
}

/** The bar that replaces the header while pages are selected. */
@Composable
private fun SelectionBar(
    state: DocumentUiState,
    onAction: (DocumentAction) -> Unit,
    onDeleted: (Int) -> Unit,
) {
    if (!state.selectionMode) return
    val selectedIds = state.selected.toList()
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = selectedIds.size.toString(),
            color = OsTheme.colors.accent,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        OsChip(
            text = stringResource(R.string.os_feature_document_impl_duplicate_pages),
            onClick = { onAction(DocumentAction.DuplicateSelected(selectedIds)) },
        )
        Spacer(Modifier.width(8.dp))
        OsIconButton(
            icon = Icons.Filled.Delete,
            contentDescription = stringResource(
                app.openscanner.core.ui.R.string.os_core_ui_action_delete,
            ),
            onClick = {
                onDeleted(selectedIds.size)
                onAction(DocumentAction.DeleteSelected)
            },
        )
        OsIconButton(
            icon = Icons.Filled.Close,
            contentDescription = stringResource(
                app.openscanner.core.ui.R.string.os_core_ui_action_clear_selection,
            ),
            onClick = { onAction(DocumentAction.ClearSelection) },
        )
    }
}

/** The page grid. Every page action is on the thumbnail itself, so nothing needs a hidden gesture. */
@Composable
private fun PageGrid(
    pages: List<Page>,
    selected: Set<PageId>,
    onToggle: (PageId) -> Unit,
    onMove: (PageId, Int) -> Unit,
    onRotate: (PageId) -> Unit,
    onReset: (PageId) -> Unit,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 150.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(bottom = 148.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(
            items = pages,
            key = { _, page -> page.id.value },
            contentType = { _, _ -> "page" },
        ) { index, page ->
            PageCell(
                page = page,
                position = index,
                total = pages.size,
                isSelected = page.id in selected,
                onToggle = { onToggle(page.id) },
                onMove = { delta -> onMove(page.id, delta) },
                onRotate = { onRotate(page.id) },
                onReset = { onReset(page.id) },
            )
        }
    }
}

@Composable
private fun PageCell(
    page: Page,
    position: Int,
    total: Int,
    isSelected: Boolean,
    onToggle: () -> Unit,
    onMove: (Int) -> Unit,
    onRotate: () -> Unit,
    onReset: () -> Unit,
) {
    val pageDescription = stringResource(R.string.os_feature_document_impl_cd_page, position + 1)
    Column {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(0.72f)
                .clip(RoundedCornerShape(OsTheme.shape.thumbnail))
                .background(if (isSelected) OsTheme.colors.accentSoft else OsTheme.colors.paper)
                .clickable(role = Role.Button, onClick = onToggle)
                .semantics {
                    contentDescription = pageDescription
                    selected = isSelected
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = (position + 1).toString(),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.headlineSmall,
            )
            if (!page.recipe.isPristine) {
                StatusBadge(
                    text = stringResource(R.string.os_feature_document_impl_edited),
                    tone = BadgeTone.ACTIVE,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp),
                )
            }
        }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OsIconButton(
                icon = Icons.Filled.Edit,
                contentDescription = stringResource(
                    R.string.os_feature_document_impl_cd_rotate,
                ),
                onClick = onRotate,
                size = 40.dp,
            )
            OsIconButton(
                icon = Icons.Filled.Close,
                contentDescription = stringResource(
                    R.string.os_feature_document_impl_cd_reset,
                ),
                onClick = onReset,
                size = 40.dp,
            )
            Spacer(Modifier.weight(1f))
            OsIconButton(
                icon = Icons.Filled.KeyboardArrowUp,
                contentDescription = stringResource(
                    R.string.os_feature_document_impl_move_left,
                ),
                onClick = { onMove(-1) },
                enabled = position > 0,
                size = 40.dp,
            )
            OsIconButton(
                icon = Icons.Filled.KeyboardArrowDown,
                contentDescription = stringResource(
                    R.string.os_feature_document_impl_move_right,
                ),
                onClick = { onMove(1) },
                enabled = position < total - 1,
                size = 40.dp,
            )
        }
    }
}

/** The details sheet (FR-LIB-005). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetailsSheet(
    document: Document,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsTheme.colors.surfaceRaised,
        contentColor = OsTheme.colors.ink,
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.os_feature_document_impl_details_title),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                OsIconButton(
                    icon = Icons.Filled.Edit,
                    contentDescription = stringResource(
                        R.string.os_feature_document_impl_cd_rename,
                    ),
                    onClick = onRename,
                )
            }
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_pages),
                value = document.pageCount.toString(),
            )
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_size),
                value = android.text.format.Formatter.formatShortFileSize(context, document.sizeBytes),
            )
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_source),
                value = document.sourceMode.id.replace('_', ' '),
            )
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_type),
                value = document.docType.id.replace('_', ' '),
            )
            DetailRow(
                label = stringResource(R.string.os_feature_document_impl_details_status),
                value = document.processingState.processingStateLabel(),
            )
            OsTextButton(
                text = stringResource(R.string.os_feature_document_impl_delete_document),
                onClick = onDelete,
                color = OsTheme.colors.error,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    OsListRow(
        title = label,
        modifier = Modifier.fillMaxWidth(),
        trailing = {
            Text(
                text = value,
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

/** Rename, as a sheet rather than a dialog: the field is the whole content (FR-LIB-005). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RenameSheet(
    initial: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var value by remember(initial) { mutableStateOf(initial) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = OsTheme.colors.surfaceRaised,
        contentColor = OsTheme.colors.ink,
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Text(
                text = stringResource(R.string.os_feature_document_impl_rename_title),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                singleLine = true,
                label = { Text(stringResource(R.string.os_feature_document_impl_rename_hint)) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(16.dp))
            OsPrimaryButton(
                text = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_done),
                onClick = { onConfirm(value) },
                enabled = value.isNotBlank(),
            )
        }
    }
}

/**
 * The route's document id, as the `CreationExtras` an assisted ViewModel reads.
 *
 * `MutableCreationExtras` directly rather than through a helper, because there is no helper:
 * `CreationExtras` is an interface with one implementation, and this is the whole of constructing one.
 * **Built per call rather than remembered**, so two documents cannot share an entry — which is the
 * property `DocumentSession` got wrong by being one app-scoped holder with one mutable field.
 */
private fun DocumentId.asCreationExtras(): CreationExtras =
    MutableCreationExtras().apply { set(DocumentViewModel.DOCUMENT_ID, this@asCreationExtras) }

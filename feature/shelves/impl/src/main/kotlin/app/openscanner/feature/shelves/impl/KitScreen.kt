// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.item
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.OsBanner
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.KitId
import app.openscanner.core.model.KitItem
import app.openscanner.core.model.KitItemId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel
import java.io.File

/**
 * One application kit (M2 6.6, FR-LIB-017): the checklist, the document that answers each line, and the export.
 *
 * Each line can carry its own size cap. The export fits every document under its line's cap (or the kit's), then hands one ZIP to the
 * share sheet. Lines with no document are named in the notice; they are left out rather than stopping the export.
 */
@Composable
fun KitScreen(
    kitId: KitId,
    onBack: () -> Unit,
    onOpenDocument: (DocumentId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osAssistedViewModel<KitViewModel>(
        key = "kit-${kitId.value}",
        extras = kitId.asKitExtras(),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LaunchedEffect(state.export) {
        val archive = state.export ?: return@LaunchedEffect
        shareArchive(context, archive.path)
        viewModel.onAction(KitAction.ExportHandled)
    }
    LaunchedEffect(state.deleted) {
        if (state.deleted) onBack()
    }
    KitContent(
        state = state,
        onAction = viewModel::onAction,
        onBack = onBack,
        onOpenDocument = onOpenDocument,
        modifier = modifier,
    )
}

/** The kit's body, given its state as a value, so the screenshot tests draw it without a ViewModel. */
@Composable
internal fun KitContent(
    state: KitUiState,
    onAction: (KitAction) -> Unit,
    onBack: () -> Unit,
    onOpenDocument: (DocumentId) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pickingFor by remember { mutableStateOf<KitItemId?>(null) }
    var newLine by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }

    val kit = state.kit
    OsScreen(
        title = kit?.name ?: stringResource(R.string.os_feature_shelves_impl_kit_title),
        modifier = modifier,
        trailing = {
            Row {
                OsIconButton(
                    icon = OsIcons.Pin,
                    contentDescription = stringResource(
                        if (state.pinned) R.string.os_feature_shelves_impl_unpin_home else R.string.os_feature_shelves_impl_pin_home,
                    ),
                    onClick = { onAction(KitAction.TogglePinned) },
                    selected = state.pinned,
                )
                OsIconButton(
                    icon = OsIcons.Delete,
                    contentDescription = stringResource(R.string.os_feature_shelves_impl_kit_delete),
                    onClick = { confirmDelete = true },
                )
                OsIconButton(
                    icon = OsIcons.Back,
                    contentDescription = stringResource(R.string.os_feature_shelves_impl_back),
                    onClick = onBack,
                )
            }
        },
    ) { contentModifier ->
        LazyColumn(contentModifier) {
            item {
                OsBanner(visible = state.failed) {
                    Text(
                        text = stringResource(R.string.os_feature_shelves_impl_error_generic),
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            item {
                KitCapRow(
                    cap = kit?.sizeCapBytes,
                    onCap = { onAction(KitAction.SetKitCap(it)) },
                )
            }
            item {
                OsPrimaryButton(
                    text = stringResource(
                        if (state.exporting) R.string.os_feature_shelves_impl_kit_exporting else R.string.os_feature_shelves_impl_kit_export,
                    ),
                    enabled = !state.exporting && state.items.isNotEmpty(),
                    onClick = { onAction(KitAction.Export) },
                    modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp),
                )
            }
            item {
                OsSectionHeader(text = stringResource(R.string.os_feature_shelves_impl_kit_checklist))
            }
            items(state.items, key = { it.id.value }) { item ->
                val document = state.documentFor(item)
                LineRow(
                    item = item,
                    document = document,
                    isFirst = item.position == state.items.first().position,
                    isLast = item.position == state.items.last().position,
                    onChoose = { pickingFor = item.id },
                    onCap = { onAction(KitAction.SetLineCap(item.id, KitCaps.next(item.capBytes))) },
                    onUp = { onAction(KitAction.Move(item.id, -1)) },
                    onDown = { onAction(KitAction.Move(item.id, 1)) },
                    onRemove = { onAction(KitAction.RemoveLine(item.id)) },
                )
            }
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp)) {
                    OutlinedTextField(
                        value = newLine,
                        onValueChange = { newLine = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.os_feature_shelves_impl_kit_line_hint)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    OsPrimaryButton(
                        text = stringResource(R.string.os_feature_shelves_impl_kit_add_line),
                        enabled = newLine.isNotBlank(),
                        onClick = {
                            onAction(KitAction.AddLine(newLine))
                            newLine = ""
                        },
                    )
                }
            }
            pickingFor?.let { picking ->
                item {
                    OsSectionHeader(text = stringResource(R.string.os_feature_shelves_impl_kit_choose_document))
                }
                items(state.documents, key = { it.id.value }) { document ->
                    OsListRow(
                        title = document.title,
                        leading = OsIcons.Page,
                        onClick = {
                            onAction(KitAction.SetDocument(picking, document.id))
                            pickingFor = null
                        },
                    )
                }
                item {
                    OsTextButton(
                        text = stringResource(R.string.os_feature_shelves_impl_kit_clear_line),
                        onClick = {
                            onAction(KitAction.SetDocument(picking, null))
                            pickingFor = null
                        },
                        modifier = Modifier.padding(horizontal = 22.dp),
                    )
                }
            }
            item {
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(stringResource(R.string.os_feature_shelves_impl_kit_delete_title)) },
            text = { Text(stringResource(R.string.os_feature_shelves_impl_kit_delete_message)) },
            confirmButton = {
                OsTextButton(
                    text = stringResource(R.string.os_feature_shelves_impl_kit_delete_confirm),
                    onClick = {
                        confirmDelete = false
                        onAction(KitAction.Delete)
                    },
                )
            },
            dismissButton = {
                OsTextButton(
                    text = stringResource(R.string.os_feature_shelves_impl_cancel),
                    onClick = { confirmDelete = false },
                )
            },
        )
    }
}

@Composable
private fun KitCapRow(cap: Long?, onCap: (Long?) -> Unit) {
    val context = LocalContext.current
    val noLimit = stringResource(R.string.os_feature_shelves_impl_kit_cap_none)
    Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.os_feature_shelves_impl_kit_cap_heading),
            style = MaterialTheme.typography.labelLarge,
            color = OsTheme.colors.inkMuted,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KitCaps.presets.forEach { preset ->
                OsChip(
                    text = KitCaps.label(context, preset, noLimit),
                    selected = cap == preset,
                    onClick = { onCap(preset) },
                )
            }
        }
    }
}

@Composable
private fun LineRow(
    item: KitItem,
    document: Document?,
    isFirst: Boolean,
    isLast: Boolean,
    onChoose: () -> Unit,
    onCap: () -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onRemove: () -> Unit,
) {
    val context = LocalContext.current
    val label = item.templateKey?.let { stringResource(kitItemLabel(it)) } ?: item.label
    val noLimit = stringResource(R.string.os_feature_shelves_impl_kit_cap_none)
    val answer = when {
        document != null -> document.title
        item.documentId != null -> stringResource(R.string.os_feature_shelves_impl_kit_line_removed)
        else -> stringResource(R.string.os_feature_shelves_impl_kit_line_empty)
    }
    val cap = stringResource(
        R.string.os_feature_shelves_impl_kit_line_cap,
        KitCaps.label(context, item.capBytes, noLimit),
    )
    OsListRow(
        title = label,
        subtitle = "$answer · $cap",
        leading = if (document != null) OsIcons.Check else OsIcons.Page,
        trailing = {
            Row {
                OsIconButton(
                    icon = OsIcons.Sliders,
                    contentDescription = stringResource(R.string.os_feature_shelves_impl_kit_line_cap_action),
                    onClick = onCap,
                )
                if (!isFirst) {
                    OsIconButton(
                        icon = OsIcons.ChevronUp,
                        contentDescription = stringResource(R.string.os_feature_shelves_impl_kit_line_up),
                        onClick = onUp,
                    )
                }
                if (!isLast) {
                    OsIconButton(
                        icon = OsIcons.ChevronDown,
                        contentDescription = stringResource(R.string.os_feature_shelves_impl_kit_line_down),
                        onClick = onDown,
                    )
                }
                OsIconButton(
                    icon = OsIcons.Remove,
                    contentDescription = stringResource(R.string.os_feature_shelves_impl_kit_line_remove),
                    onClick = onRemove,
                )
            }
        },
        onClick = onChoose,
    )
}

/** Hands the archive to the share sheet through the app's FileProvider, with a read grant for that one file. */
private fun shareArchive(context: Context, path: String) {
    val uri = FileProvider.getUriForFile(context, context.packageName + FILE_PROVIDER_SUFFIX, File(path))
    val send = Intent(Intent.ACTION_SEND).apply {
        type = ARCHIVE_MIME_TYPE
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

private const val FILE_PROVIDER_SUFFIX = ".fileprovider"
private const val ARCHIVE_MIME_TYPE = "application/zip"

private fun KitId.asKitExtras(): CreationExtras =
    MutableCreationExtras().apply { set(KitViewModel.KIT_ID, this@asKitExtras) }

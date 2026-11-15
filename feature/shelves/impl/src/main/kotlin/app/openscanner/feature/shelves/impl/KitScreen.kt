// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.shelves.impl

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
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
import app.openscanner.core.domain.kit.KitExport
import app.openscanner.core.domain.kit.KitExportMode
import app.openscanner.core.model.Document
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.KitId
import app.openscanner.core.model.KitItem
import app.openscanner.core.model.KitItemId
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsWorkbenchListFrame
import app.openscanner.core.ui.osAssistedViewModel
import java.io.File

/**
 * One application kit (M2 6.6, FR-LIB-017): the checklist, the document that answers each line, and the export.
 *
 * Each line can carry its own size cap. The export fits every document under its line's cap (or the kit's), then hands the kit to the share
 * sheet: one PDF with a bookmark per line, or a ZIP of separate PDFs, as the person chose. Lines with no document are named in the notice;
 * they are left out rather than stopping the export.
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
    val undoHost = LocalUndoHost.current
    val inTrash = stringResource(R.string.os_feature_shelves_impl_kit_in_trash)
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    val context = LocalContext.current

    LaunchedEffect(state.export) {
        val archive = state.export ?: return@LaunchedEffect
        val shared = shareArchive(context, archive)
        viewModel.onAction(if (shared) KitAction.ExportHandled else KitAction.ShareFailed)
    }
    LaunchedEffect(state.deleted) {
        if (!state.deleted) return@LaunchedEffect
        // Deleted to Trash at once (Y1 + Y2): the page closes and the screen behind offers Undo.
        state.trashed?.let { item ->
            undoHost?.showUndo(inTrash, undoLabel) { viewModel.putBack(item) }
        }
        onBack()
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
    // Saved, not remembered: a line being typed survives the process being killed in the background (library-organise #26).
    var newLine by rememberSaveable { mutableStateOf("") }
    var pendingAdd by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.added) {
        val sent = pendingAdd ?: return@LaunchedEffect
        if (newLine == sent) newLine = ""
        pendingAdd = null
    }
    var renaming by remember { mutableStateOf(false) }
    // The document picker's search, kept across a rotation like the line being typed (A9c-019).
    var pickerQuery by rememberSaveable { mutableStateOf("") }


    val kit = state.kit
    // One lookup per change of the library, not a scan of every document for each checklist line (5,000 documents, 20 lines).
    val documentsById = remember(state.documents) { state.documents.associateBy { it.id } }
    // The picker's list is filtered once per change, not on every keystroke in the line field above it.
    val pickerCandidates = remember(state.documents, pickerQuery) { pickerDocuments(state.documents, pickerQuery) }
    OsWorkbenchListFrame(
        title = kit?.name ?: stringResource(R.string.os_feature_shelves_impl_kit_title),
        onBack = onBack,
        modifier = modifier,
        actions = {
            OsIconButton(
                icon = OsIcons.Edit,
                contentDescription = stringResource(R.string.os_feature_shelves_impl_rename_action),
                onClick = { renaming = true },
            )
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
                onClick = { onAction(KitAction.Delete) },
            )
        },
    ) { contentModifier ->
        LazyColumn(contentModifier) {
            item {
                OsBanner(visible = state.failed, onDismiss = { onAction(KitAction.DismissError) }) {
                    Text(
                        text = stringResource(R.string.os_feature_shelves_impl_error_generic),
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            item {
                OsBanner(visible = state.shareFailed, onDismiss = { onAction(KitAction.DismissError) }) {
                    Text(
                        text = stringResource(R.string.os_feature_shelves_impl_kit_share_failed),
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            item {
                OsBanner(visible = state.skipped.isNotEmpty(), onDismiss = { onAction(KitAction.DismissError) }) {
                    Text(
                        text = stringResource(R.string.os_feature_shelves_impl_kit_export_skipped, state.skipped.joinToString(", ")),
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            item {
                OsBanner(visible = state.overCap.isNotEmpty(), onDismiss = { onAction(KitAction.DismissError) }) {
                    Text(
                        text = stringResource(R.string.os_feature_shelves_impl_kit_export_over_cap, state.overCap.joinToString(", ")),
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
                KitExportModeRow(
                    mode = state.exportMode,
                    onMode = { onAction(KitAction.ChooseExportMode(it)) },
                )
            }
            item {
                OsPrimaryButton(
                    text = stringResource(
                        when {
                            state.exporting -> R.string.os_feature_shelves_impl_kit_exporting
                            state.exportMode == KitExportMode.ZIP -> R.string.os_feature_shelves_impl_kit_export_zip
                            else -> R.string.os_feature_shelves_impl_kit_export_pdf
                        },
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
                val document = item.documentId?.let { documentsById[it] }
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
                            pendingAdd = newLine
                            onAction(KitAction.AddLine(newLine))
                        },
                    )
                }
            }
            pickingFor?.let { picking ->
                item {
                    OsSectionHeader(text = stringResource(R.string.os_feature_shelves_impl_kit_choose_document))
                }
                item {
                    PickerSearchField(query = pickerQuery, onQuery = { pickerQuery = it })
                }
                items(pickerCandidates, key = { it.id.value }) { document ->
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
    if (renaming) {
        ShelfRenameSheet(
            initial = kit?.name.orEmpty(),
            onConfirm = {
                onAction(KitAction.Rename(it))
                renaming = false
            },
            onDismiss = { renaming = false },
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
        // Wraps: five size chips do not fit one row at a large font or on a narrow phone, and the last ones were cut off.
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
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

/**
 * The format the kit exports in: one PDF, or separate files in a ZIP (FR-LIB-017). A labelled radio-style choice, like the cap row above it:
 * each option is a radio button to TalkBack, and says whether it is the chosen one.
 */
@Composable
private fun KitExportModeRow(mode: KitExportMode, onMode: (KitExportMode) -> Unit) {
    val options = listOf(
        KitExportMode.MERGED_PDF to R.string.os_feature_shelves_impl_kit_format_pdf,
        KitExportMode.ZIP to R.string.os_feature_shelves_impl_kit_format_zip,
    )
    Column(Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.os_feature_shelves_impl_kit_format_heading),
            style = MaterialTheme.typography.labelLarge,
            color = OsTheme.colors.inkMuted,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.selectableGroup(),
        ) {
            options.forEach { (option, label) ->
                val picked = option == mode
                OsChip(
                    text = stringResource(label),
                    selected = picked,
                    onClick = { onMode(option) },
                    modifier = Modifier.semantics {
                        role = Role.RadioButton
                        selected = picked
                    },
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
    Column(Modifier.fillMaxWidth()) {
        OsListRow(
            title = label,
            subtitle = "$answer · $cap",
            leading = if (document != null) OsIcons.Check else OsIcons.Page,
            onClick = onChoose,
        )
        // The line's four actions sit on their own row under the name, so the name and the answer keep the width of the row
        // instead of being squeezed beside four 48 dp targets (A9c-DEF08).
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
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
    }
}

/**
 * Hands the export to the share sheet through the app's FileProvider, with a read grant for that one file. False when the file cannot be
 * given out or no sheet can open, so the screen can say so rather than the app ending in this composition.
 */
private fun shareArchive(context: Context, archive: KitExport): Boolean = runCatching {
    val uri = FileProvider.getUriForFile(context, context.packageName + FILE_PROVIDER_SUFFIX, File(archive.path))
    val send = Intent(Intent.ACTION_SEND).apply {
        type = if (archive.mode == KitExportMode.ZIP) ARCHIVE_MIME_TYPE else PDF_MIME_TYPE
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}.isSuccess

private const val FILE_PROVIDER_SUFFIX = ".fileprovider"
private const val ARCHIVE_MIME_TYPE = "application/zip"
private const val PDF_MIME_TYPE = "application/pdf"

private fun KitId.asKitExtras(): CreationExtras =
    MutableCreationExtras().apply { set(KitViewModel.KIT_ID, this@asKitExtras) }

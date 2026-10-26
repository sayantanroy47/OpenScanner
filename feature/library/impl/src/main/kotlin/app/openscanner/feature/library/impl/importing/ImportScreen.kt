// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.library.impl.importing

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.importing.PdfImportMode
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsFileDropTarget
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel
import app.openscanner.feature.library.impl.R

/**
 * Bringing pictures and files in as scan pages (M1 1.12-01, 1.12-02, FR-LIB-001, FR-EDT-008).
 *
 * Two doors, because they are two different pickers: the photo picker for pictures from the gallery, and the document picker
 * for a PDF, a TIFF or a picture in any folder. Neither needs a storage permission - the person picks, and the app is
 * handed exactly what was picked. What follows is the same for both: the files are copied in, the import runs in the
 * background, and this screen shows how far it is, and what to do next.
 */
@Composable
fun ImportScreen(
    target: DocumentId?,
    workId: String?,
    onBack: () -> Unit,
    onOpenDocument: (DocumentId) -> Unit,
    modifier: Modifier = Modifier,
    /** Content URIs dropped onto the screen that opened this import (FR-UX-014), chosen at once as if picked. */
    dropped: List<String> = emptyList(),
) {
    val viewModel = osAssistedViewModel<ImportViewModel>(
        key = "import-${target?.value}-$workId",
        extras = extrasOf(target, workId),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()

    // The view model takes a pick only while it is still choosing, so a screen that is rebuilt does not import the drop twice.
    LaunchedEffect(Unit) {
        if (dropped.isNotEmpty()) viewModel.onAction(ImportAction.Picked(dropped.map(Uri::parse)))
    }

    val photos = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        viewModel.onAction(ImportAction.Picked(uris))
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        viewModel.onAction(ImportAction.Picked(uris))
    }

    // A PDF or picture dropped from another window is imported exactly as a picked one is (FR-UX-014).
    OsFileDropTarget(
        onDrop = { uris -> viewModel.onAction(ImportAction.Picked(uris)) },
        modifier = modifier,
    ) {
        ImportContent(
            state = state,
            onPickPhotos = { photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            onPickFiles = { files.launch(arrayOf("application/pdf", "image/*", "image/tiff")) },
            onPdfMode = { viewModel.onAction(ImportAction.PdfModeChosen(it)) },
            onBack = onBack,
            onOpenDocument = onOpenDocument,
        )
    }
}

/** The import screen without its view model and pickers, so each of its phases can be drawn on its own (a screenshot). */
@Composable
internal fun ImportContent(
    state: ImportUiState,
    onPickPhotos: () -> Unit,
    onPickFiles: () -> Unit,
    onBack: () -> Unit,
    onOpenDocument: (DocumentId) -> Unit,
    onPdfMode: (PdfImportMode) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    OsScreen(
        title = stringResource(R.string.os_feature_library_impl_import_title),
        modifier = modifier,
        onBack = onBack,
    ) { contentModifier ->
        Column(contentModifier.fillMaxSize()) {
            when (state.phase) {
                ImportPhase.CHOOSE -> {
                    PdfModeChoice(mode = state.pdfs, onMode = onPdfMode)
                    // The two doors as one card, as the settings groups are drawn.
                    androidx.compose.foundation.layout.Column(
                        Modifier
                            .padding(horizontal = 18.dp, vertical = 12.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(OsTheme.colors.card)
                            .border(1.dp, OsTheme.colors.outline, RoundedCornerShape(20.dp)),
                    ) {
                        OsListRow(
                            leading = OsIcons.Image,
                            trailing = { Chevron() },
                            title = stringResource(R.string.os_feature_library_impl_import_photos),
                            subtitle = stringResource(R.string.os_feature_library_impl_import_photos_subtitle),
                            onClick = onPickPhotos,
                        )
                        app.openscanner.core.designsystem.component.OsDivider()
                        OsListRow(
                            leading = OsIcons.Download,
                            trailing = { Chevron() },
                            title = stringResource(R.string.os_feature_library_impl_import_files),
                            subtitle = stringResource(R.string.os_feature_library_impl_import_files_subtitle),
                            onClick = onPickFiles,
                        )
                    }
                }

                ImportPhase.STAGING -> {
                    Status(stringResource(R.string.os_feature_library_impl_import_copying))
                }

                ImportPhase.RUNNING -> {
                    Status(stringResource(R.string.os_feature_library_impl_import_running))
                    if (state.total > 0) {
                        Text(
                            text = pluralStringResource(
                                R.plurals.os_feature_library_impl_import_progress,
                                state.total,
                                state.done,
                                state.total,
                            ),
                            color = OsTheme.colors.inkMuted,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 20.dp),
                        )
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { state.done.toFloat() / state.total },
                            color = OsTheme.colors.accent,
                            trackColor = OsTheme.colors.outline,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                        )
                    }
                }

                ImportPhase.DONE -> {
                    Done(state, onBack, onOpenDocument)
                }

                ImportPhase.FAILED -> {
                    Status(stringResource(R.string.os_feature_library_impl_import_failed))
                    if (state.phoneFull) PhoneFull()
                    state.outcome?.failed?.takeIf { it.isNotEmpty() }?.let { Failures(it) }
                    OsTextButton(
                        text = stringResource(R.string.os_feature_library_impl_import_close),
                        onClick = onBack,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
}

/** What a PDF the person chooses becomes: kept as a PDF document (the default), or made into a scan of its pages (FR-CAP-012). */
@Composable
private fun PdfModeChoice(mode: PdfImportMode, onMode: (PdfImportMode) -> Unit) {
    Column(Modifier.padding(horizontal = 18.dp, vertical = 4.dp)) {
        Text(
            text = stringResource(R.string.os_feature_library_impl_import_pdfs_label),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.labelLarge,
        )
        Row(
            modifier = Modifier.padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PdfModeOption(
                option = PdfImportMode.DOCUMENT,
                selected = mode,
                label = R.string.os_feature_library_impl_import_pdfs_document,
                onMode = onMode,
            )
            PdfModeOption(
                option = PdfImportMode.SCAN,
                selected = mode,
                label = R.string.os_feature_library_impl_import_pdfs_scan,
                onMode = onMode,
            )
        }
        Text(
            text = stringResource(
                if (mode == PdfImportMode.SCAN) {
                    R.string.os_feature_library_impl_import_pdfs_scan_hint
                } else {
                    R.string.os_feature_library_impl_import_pdfs_document_hint
                },
            ),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** One of the two PDF choices: a chip that TalkBack reads as a radio button, selected or not. */
@Composable
private fun PdfModeOption(
    option: PdfImportMode,
    selected: PdfImportMode,
    label: Int,
    onMode: (PdfImportMode) -> Unit,
) {
    val isSelected = option == selected
    OsChip(
        text = stringResource(label),
        selected = isSelected,
        onClick = { onMode(option) },
        modifier = Modifier.semantics {
            role = Role.RadioButton
            this.selected = isSelected
        },
    )
}

@Composable
private fun Status(text: String) {
    Text(
        text = text,
        color = OsTheme.colors.ink,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
    )
}

@Composable
private fun Done(state: ImportUiState, onBack: () -> Unit, onOpenDocument: (DocumentId) -> Unit) {
    val outcome = state.outcome ?: return
    Status(
        pluralStringResource(
            R.plurals.os_feature_library_impl_import_done,
            outcome.pagesImported,
            outcome.pagesImported,
        ),
    )
    if (state.phoneFull) PhoneFull()
    if (outcome.failed.isNotEmpty()) Failures(outcome.failed)
    val openable = state.openable
    if (openable != null) {
        OsPrimaryButton(
            text = stringResource(R.string.os_feature_library_impl_import_open),
            onClick = { onOpenDocument(openable) },
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
    }
    OsTextButton(
        text = stringResource(R.string.os_feature_library_impl_import_close),
        onClick = onBack,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
    )
}

/** Said when copying stopped for want of space: the files left out are not named, since none of them is unreadable. */
@Composable
private fun PhoneFull() {
    Text(
        text = stringResource(R.string.os_feature_library_impl_import_phone_full),
        color = OsTheme.colors.error,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
    )
}

/** What could not be brought in, by name, so the person knows which file to look at. */
@Composable
private fun Failures(names: List<String>) {
    Text(
        text = stringResource(R.string.os_feature_library_impl_import_left_out),
        color = OsTheme.colors.error,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
    )
    names.take(MAX_NAMES_SHOWN).forEach { name ->
        Text(
            text = name,
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
    }
    if (names.size > MAX_NAMES_SHOWN) {
        Text(
            text = pluralStringResource(
                R.plurals.os_feature_library_impl_import_and_more,
                names.size - MAX_NAMES_SHOWN,
                names.size - MAX_NAMES_SHOWN,
            ),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 20.dp),
        )
    }
}

private fun extrasOf(target: DocumentId?, workId: String?): CreationExtras = MutableCreationExtras().apply {
    target?.let { set(ImportViewModel.TARGET, it.value) }
    workId?.let { set(ImportViewModel.WORK_ID, it) }
}

private const val MAX_NAMES_SHOWN = 8

/** The quiet "goes somewhere" mark at the end of a row. */
@Composable
private fun Chevron() {
    Icon(OsIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp))
}

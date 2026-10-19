// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.content.Intent
import android.net.Uri
import android.print.PrintAttributes
import android.print.PrintManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.MutableCreationExtras
import app.openscanner.core.data.document.DocumentRepository
import app.openscanner.core.designsystem.component.ChipTone
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSegmentedControl
import app.openscanner.core.designsystem.component.OsSwitchRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.designsystem.theme.tabular
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.ExportPresets
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.domain.pii.PiiKind
import app.openscanner.core.model.DocumentId
import app.openscanner.core.model.DocumentType
import app.openscanner.core.model.PaperPreset
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The share and save sheet (FR-SND-001, FR-SND-002).
 *
 * Format, page range, the searchable-text switch, the real size, and three actions: share through the
 * system chooser, save through the Storage Access Framework, or print through Android's print
 * framework. Everything the sheet shows comes from an artifact it actually built, so "4.2 MB" is a
 * measurement rather than an estimate.
 */
@Composable
fun ShareScreen(
    documentId: DocumentId,
    onDismiss: () -> Unit,
    /** Opens the recipe list for this document: the person picks a saved recipe and runs it on the shared file (FR-WFL-003). */
    onRunRecipe: (DocumentId) -> Unit,
    modifier: Modifier = Modifier,
    /** Opens the system's chooser as soon as the default file is ready (the review's Share); the sheet stays behind it. */
    quick: Boolean = false,
) {
    val context = LocalContext.current
    val viewModel = osAssistedViewModel<ShareViewModel>(
        key = "share-${documentId.value}",
        extras = documentId.asShareCreationExtras(),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    val scope = rememberCoroutineScope()
    // Saving writes into a folder the person chose once: the picker returns a tree, the app keeps a persisted grant on it,
    // and every later save is one tap with no storage permission (FR-SND-002, M1 1.11-10).
    fun saveInto(folder: Uri) {
        val artifact = state.artifact ?: return
        viewModel.onAction(ShareAction.MarkBusy)
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                FolderSaver.save(artifact, SafFolderSink(context.contentResolver, folder))
            }
            viewModel.onAction(if (saved != null) ShareAction.Saved(saved) else ShareAction.ExportFailed("save_failed"))
        }
    }

    var quickDone by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(quick, state.artifact, state.estimating) {
        val artifact = state.artifact
        if (!quick || quickDone || artifact == null || state.estimating) return@LaunchedEffect
        quickDone = true
        val files = ShareIntents.filesOf(artifact)
        if (ShareIntents.hasReceiver(context, artifact, files)) {
            context.startActivity(ShareIntents.chooser(context, artifact, files))
            viewModel.onAction(ShareAction.HandedOff)
        } else {
            viewModel.onAction(ShareAction.ExportFailed("no_apps"))
        }
    }

    var savePending by remember { mutableStateOf(false) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { folder ->
        if (folder != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.takePersistableUriPermission(folder, flags) }
            viewModel.onAction(ShareAction.SetDefaultFolder(folder.toString()))
            if (savePending) saveInto(folder)
        }
        savePending = false
    }

    // The board draws Share as a sheet risen over the document it shares: the document's title shows dimmed above it,
    // and tapping that strip closes the sheet.
    Box(modifier.fillMaxSize().background(OsTheme.colors.scrim)) {
        Column(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .height(96.dp)
                    .clickable(onClick = onDismiss),
            ) {
                Text(
                    text = state.document?.title.orEmpty(),
                    color = OsTheme.colors.inkFaint,
                    style = MaterialTheme.typography.headlineMedium,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 22.dp, end = 22.dp, top = 28.dp),
                )
            }
            val sheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
            Column(
                Modifier
                    .fillMaxSize()
                    .shadow(24.dp, sheet)
                    .clip(sheet)
                    .background(OsTheme.colors.paper)
                    .border(1.dp, OsTheme.colors.rim, sheet)
                    .navigationBarsPadding()
                    .padding(start = 22.dp, end = 22.dp, bottom = 16.dp),
            ) {
                Box(
                    Modifier
                        .padding(top = 10.dp)
                        .size(width = 40.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(OsTheme.colors.outline)
                        .align(Alignment.CenterHorizontally),
                )
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.os_feature_sendto_impl_title),
                            color = OsTheme.colors.ink,
                            style = MaterialTheme.typography.headlineSmall,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = fileName(state.fileBaseName ?: state.document?.title, state.format),
                            color = OsTheme.colors.inkFaint,
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp).tabular(),
                        )
                    }
                    OsIconButton(
                        icon = OsIcons.Close,
                        contentDescription = stringResource(R.string.os_feature_sendto_impl_cd_close),
                        onClick = onDismiss,
                    )
                }

                // The options scroll; the sheet's actions below stay where a thumb is, whatever is open above them.
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    FormatRow(
                        selected = state.format,
                        isTable = state.document?.docType == DocumentType.TABLE,
                        isEvidence = state.document?.docType == DocumentType.EVIDENCE,
                        onSelect = { viewModel.onAction(ShareAction.SetFormat(it)) },
                    )

                    if (state.pageCount > 1 && !state.isPdfDocument) {
                        RangeRow(
                            state = state,
                            onText = { viewModel.onAction(ShareAction.SetRangeText(it)) },
                            onClear = { viewModel.onAction(ShareAction.ClearRange) },
                        )
                    }

                    if (state.format == ExportFormat.PDF) {
                        SizeTargetRow(
                            selected = state.sizeTargetBytes,
                            onSelect = { viewModel.onAction(ShareAction.SetSizeTarget(it)) },
                        )
                    }
                    SizeEstimateCard(state)

                    ShareSafeSection(
                        state = state,
                        onUseMasked = { viewModel.onAction(ShareAction.UseMaskedCopy) },
                        onUseOriginal = { viewModel.onAction(ShareAction.UseOriginal) },
                        onToggle = { viewModel.onAction(ShareAction.ToggleFinding(it)) },
                        onCheck = { viewModel.onAction(ShareAction.SetShareSafeCheck(it)) },
                    )

                    if (state.format == ExportFormat.PDF) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.os_feature_sendto_impl_searchable),
                                    color = OsTheme.colors.ink,
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    text = stringResource(R.string.os_feature_sendto_impl_searchable_subtitle),
                                    color = OsTheme.colors.inkFaint,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            androidx.compose.material3.Switch(
                                // A masked copy never carries the recognised text: the words under the black boxes would stay in it.
                                checked = state.includeTextLayer && !state.masking,
                                enabled = !state.masking,
                                onCheckedChange = { viewModel.onAction(ShareAction.SetIncludeTextLayer(it)) },
                                colors = androidx.compose.material3.SwitchDefaults.colors(
                                    checkedThumbColor = androidx.compose.ui.graphics.Color.White,
                                    checkedTrackColor = OsTheme.colors.accent,
                                    checkedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
                                    uncheckedThumbColor = androidx.compose.ui.graphics.Color.White,
                                    uncheckedTrackColor = OsTheme.colors.outline,
                                    uncheckedBorderColor = androidx.compose.ui.graphics.Color.Transparent,
                                ),
                            )
                        }
                    }

                    MoreOptions(
                        state = state,
                        onPageSize = { viewModel.onAction(ShareAction.SetPageSize(it)) },
                        onQuality = { viewModel.onAction(ShareAction.SetQuality(it)) },
                        onTemplate = { viewModel.onAction(ShareAction.SetFilenameTemplate(it)) },
                    )

                    PresetRow(
                        state = state,
                        onApply = { viewModel.onAction(ShareAction.ApplyPreset(it)) },
                        onSave = { viewModel.onAction(ShareAction.SavePreset(it)) },
                        onDelete = { viewModel.onAction(ShareAction.DeletePreset(it)) },
                    )

                    state.messageKey?.let { key ->
                        Text(
                            text = stringResource(
                                when (key) {
                                    "saved" -> R.string.os_feature_sendto_impl_saved

                                    "save_failed" -> R.string.os_feature_sendto_impl_save_failed

                                    // The share button's own precondition. Saying "the export failed" about a file that was
                                    // built correctly would send the user looking for free space.
                                    "no_apps" -> R.string.os_feature_sendto_impl_no_apps

                                    "share_safe_none_selected" -> R.string.os_feature_sendto_impl_share_safe_none_selected

                                    "export_too_many_pages" -> R.string.os_feature_sendto_impl_too_many_pages

                                    "export_too_large" -> R.string.os_feature_sendto_impl_too_large

                                    "export_no_text" -> R.string.os_feature_sendto_impl_no_text

                                    else -> R.string.os_feature_sendto_impl_export_failed
                                },
                            ),
                            // A saved file is good news and is not drawn as an error.
                            color = if (key == "saved") OsTheme.colors.inkMuted else OsTheme.colors.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OsSecondaryButton(
                        text = stringResource(R.string.os_feature_sendto_impl_save),
                        icon = OsIcons.Download,
                        enabled = state.canExport && state.artifact != null,
                        modifier = Modifier.weight(1f),
                        onClick = {
                            val folder = state.defaultFolderUri?.let(Uri::parse)
                            val stillGranted = folder != null && context.contentResolver.persistedUriPermissions.any {
                                it.uri == folder && it.isWritePermission
                            }
                            if (folder != null && stillGranted) {
                                saveInto(folder)
                            } else {
                                savePending = true
                                folderPicker.launch(null)
                            }
                        },
                    )
                    // Printing a PDF goes through Android's print framework, which is what gives the user the system's print
                    // preview and every installed print service without the app knowing any of them (FR-SND-001).
                    if (state.format == ExportFormat.PDF) {
                        OsSecondaryButton(
                            text = stringResource(R.string.os_feature_sendto_impl_print),
                            icon = OsIcons.Print,
                            enabled = state.canExport && state.artifact != null,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                val artifact = state.artifact ?: return@OsSecondaryButton
                                printPdf(context, artifact.path, state.document?.title.orEmpty())
                                viewModel.onAction(ShareAction.HandedOff)
                            },
                        )
                    }
                }
                if (state.defaultFolderUri != null) {
                    OsTextButton(
                        text = stringResource(R.string.os_feature_sendto_impl_change_folder),
                        onClick = {
                            savePending = false
                            folderPicker.launch(null)
                        },
                    )
                }
                // A recipe runs on the shared file as a batch, the same as one chosen from the library's selection.
                OsTextButton(
                    text = stringResource(R.string.os_feature_sendto_impl_run_recipe),
                    onClick = { onRunRecipe(documentId) },
                )
                SendTargetsRow(
                    documentId = documentId,
                    document = state.document,
                    pageCount = state.pageCount,
                    enabled = state.canExport,
                    buildArtifact = { viewModel.buildNow() },
                    onHandedOff = { viewModel.onAction(ShareAction.HandedOff) },
                    scope = scope,
                )
                Spacer(Modifier.height(10.dp))
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_sendto_impl_share_to_app),
                    icon = OsIcons.Share,
                    enabled = state.canExport && state.artifact != null,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val artifact = state.artifact ?: return@OsPrimaryButton
                        val files = ShareIntents.filesOf(artifact)
                        if (!ShareIntents.hasReceiver(context, artifact, files)) {
                            viewModel.onAction(ShareAction.ExportFailed("no_apps"))
                        } else {
                            context.startActivity(ShareIntents.chooser(context, artifact, files))
                            viewModel.onAction(ShareAction.HandedOff)
                        }
                    },
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        OsIcons.Shield,
                        contentDescription = null,
                        tint = OsTheme.colors.inkFaint,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = stringResource(R.string.os_feature_sendto_impl_privacy_note),
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

/** "Scan 6 Oct, 09.12.pdf": what the shared file will be called, as the board shows under the title. */
@Composable
private fun fileName(title: String?, format: ExportFormat): String {
    val base = (title ?: "OpenScanner").replace(':', '.').replace('/', '-')
    val extension = when (format) {
        ExportFormat.PDF -> "pdf"
        ExportFormat.JPG -> "jpg"
        ExportFormat.ZIP -> "zip"
        ExportFormat.LONG_IMAGE -> "jpg"
        ExportFormat.TXT -> "txt"
        ExportFormat.XLSX -> "xlsx"
        ExportFormat.CSV -> "csv"
        ExportFormat.EVIDENCE -> "zip"
        ExportFormat.DOCX -> "docx"
        ExportFormat.PPTX -> "pptx"
        ExportFormat.HTML -> "html"
        ExportFormat.MARKDOWN -> "zip"
        ExportFormat.JSON -> "json"
        ExportFormat.EPUB -> "epub"
    }
    return "$base.$extension"
}

/** The format segmented control; unavailable formats are simply absent (FR-SND-001). */
@Composable
private fun FormatRow(
    selected: ExportFormat,
    isTable: Boolean,
    isEvidence: Boolean,
    onSelect: (ExportFormat) -> Unit,
) {
    val options = if (isEvidence) {
        // Evidence is shared as the signed originals with their record; the other formats are for the pictures (M1 1.23-03).
        listOf(ExportFormat.EVIDENCE, ExportFormat.PDF, ExportFormat.JPG, ExportFormat.ZIP)
    } else if (isTable) {
        // A table is a spreadsheet, CSV, a PDF of the page or its text; the picture formats are for pages.
        listOf(ExportFormat.XLSX, ExportFormat.CSV, ExportFormat.PDF, ExportFormat.TXT)
    } else {
        listOf(
            ExportFormat.PDF,
            ExportFormat.JPG,
            ExportFormat.ZIP,
            ExportFormat.LONG_IMAGE,
            ExportFormat.TXT,
            // The office documents keep the text and layout of the pages (M5 5.3): the same formats the Convert tool offers.
            ExportFormat.DOCX,
            ExportFormat.PPTX,
            ExportFormat.HTML,
            ExportFormat.MARKDOWN,
            ExportFormat.JSON,
            ExportFormat.EPUB,
        )
    }
    SheetLabel(stringResource(R.string.os_feature_sendto_impl_format_title))
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { format ->
            OsChip(
                text = stringResource(
                    when (format) {
                        ExportFormat.PDF -> R.string.os_feature_sendto_impl_format_pdf
                        ExportFormat.JPG -> R.string.os_feature_sendto_impl_format_jpg
                        ExportFormat.ZIP -> R.string.os_feature_sendto_impl_format_zip
                        ExportFormat.LONG_IMAGE -> R.string.os_feature_sendto_impl_format_long_image
                        ExportFormat.TXT -> R.string.os_feature_sendto_impl_format_txt
                        ExportFormat.XLSX -> R.string.os_feature_sendto_impl_format_xlsx
                        ExportFormat.CSV -> R.string.os_feature_sendto_impl_format_csv
                        ExportFormat.EVIDENCE -> R.string.os_feature_sendto_impl_format_evidence
                        ExportFormat.DOCX -> R.string.os_feature_sendto_impl_format_docx
                        ExportFormat.PPTX -> R.string.os_feature_sendto_impl_format_pptx
                        ExportFormat.HTML -> R.string.os_feature_sendto_impl_format_html
                        ExportFormat.MARKDOWN -> R.string.os_feature_sendto_impl_format_markdown
                        ExportFormat.JSON -> R.string.os_feature_sendto_impl_format_json
                        ExportFormat.EPUB -> R.string.os_feature_sendto_impl_format_epub
                    },
                ),
                onClick = { onSelect(format) },
                selected = format == selected,
                modifier = Modifier.height(40.dp),
            )
        }
    }
}

/**
 * What the board's sheet leaves out but a person sometimes needs (M1 1.11-09, 1.11-10): the paper a PDF is laid on, the JPEG
 * quality when no size ceiling is choosing it, and the name the file gets. Folded away by default, so the sheet stays the board's.
 */
@Composable
private fun MoreOptions(
    state: ShareUiState,
    onPageSize: (PaperPreset) -> Unit,
    onQuality: (Int) -> Unit,
    onTemplate: (String) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { open = !open }
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.os_feature_sendto_impl_more_options),
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (open) OsIcons.ChevronUp else OsIcons.ChevronDown,
                contentDescription = null,
                tint = OsTheme.colors.inkMuted,
            )
        }
        if (!open) return@Column

        if (state.format == ExportFormat.PDF) {
            SheetLabel(stringResource(R.string.os_feature_sendto_impl_paper_label))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PAPER_CHOICES.forEach { (preset, label) ->
                    OsChip(
                        text = stringResource(label),
                        onClick = { onPageSize(preset) },
                        selected = state.pageSize == preset,
                        tone = ChipTone.INK,
                    )
                }
            }
        }

        if (state.qualityApplies) {
            // The slider moves locally and commits on release: the export is rebuilt once per decision, not per pixel.
            var quality by remember(state.quality) { mutableFloatStateOf(state.quality.toFloat()) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                SheetLabel(stringResource(R.string.os_feature_sendto_impl_quality_label))
                Spacer(Modifier.weight(1f))
                Text(
                    text = quality.toInt().toString(),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Slider(
                value = quality,
                onValueChange = { quality = it },
                onValueChangeFinished = { onQuality(quality.toInt()) },
                valueRange = ShareViewModel.MIN_QUALITY.toFloat()..ShareViewModel.MAX_QUALITY.toFloat(),
                colors = SliderDefaults.colors(
                    thumbColor = OsTheme.colors.ink,
                    activeTrackColor = OsTheme.colors.ink,
                    inactiveTrackColor = OsTheme.colors.outline,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        SheetLabel(stringResource(R.string.os_feature_sendto_impl_name_label))
        var template by remember(state.filenameTemplate, state.defaultTemplate) {
            mutableStateOf(state.filenameTemplate ?: state.defaultTemplate)
        }
        BasicTextField(
            value = template,
            onValueChange = {
                template = it
                onTemplate(it)
            },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = OsTheme.colors.ink),
            cursorBrush = SolidColor(OsTheme.colors.ink),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(OsTheme.colors.field)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        )
        FlowRow(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TEMPLATE_TOKENS.forEach { token ->
                OsChip(
                    text = token,
                    onClick = {
                        // A word is added after a space, so "{title}" and "{date}" make "Invoice 2026-10-13", not one word.
                        val joiner = if (template.isEmpty() || template.last() in " _-.") "" else " "
                        template = template + joiner + token
                        onTemplate(template)
                    },
                    tone = ChipTone.INK,
                )
            }
        }
        Text(
            text = stringResource(R.string.os_feature_sendto_impl_name_hint),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

private val PAPER_CHOICES = listOf(
    PaperPreset.AUTO to R.string.os_feature_sendto_impl_paper_auto,
    PaperPreset.A4 to R.string.os_feature_sendto_impl_paper_a4,
    PaperPreset.LETTER to R.string.os_feature_sendto_impl_paper_letter,
    PaperPreset.LEGAL to R.string.os_feature_sendto_impl_paper_legal,
    PaperPreset.A5 to R.string.os_feature_sendto_impl_paper_a5,
)

/** The template words worth a tap; the rest ({type}, {counter:3}, {date:yyyy}) are typed. */
private val TEMPLATE_TOKENS = listOf("{title}", "{date}", "{time}", "{pages}")

/** A group's label inside the sheet: the board's 13px, 600, faint ink, sentence case. */
/**
 * The share-safe check (FR-SND-018): the offer that comes before the share button, the list of what a masked copy hides, and
 * the switch that turns the check off. The original is never changed by any of it.
 */
@Composable
private fun ShareSafeSection(
    state: ShareUiState,
    onUseMasked: () -> Unit,
    onUseOriginal: () -> Unit,
    onToggle: (String) -> Unit,
    onCheck: (Boolean) -> Unit,
) {
    val findings = state.piiFindings
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        if (state.shareSafeOffered) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(OsTheme.colors.surface)
                    .padding(16.dp),
            ) {
                Text(
                    text = stringResource(R.string.os_feature_sendto_impl_share_safe_title),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = pluralStringResource(
                        R.plurals.os_feature_sendto_impl_share_safe_found,
                        findings.size,
                        findings.size,
                    ),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    OsPrimaryButton(
                        text = stringResource(R.string.os_feature_sendto_impl_share_safe_masked_action),
                        onClick = onUseMasked,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    OsSecondaryButton(
                        text = stringResource(R.string.os_feature_sendto_impl_share_safe_original_action),
                        onClick = onUseOriginal,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else if (state.maskedCopy) {
            Text(
                text = stringResource(R.string.os_feature_sendto_impl_share_safe_masked_note),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodySmall,
            )
            findings.forEach { finding ->
                OsSwitchRow(
                    title = stringResource(piiKindLabel(finding.kind)),
                    subtitle = finding.last4.takeIf { it.isNotEmpty() }
                        ?.let { stringResource(R.string.os_feature_sendto_impl_share_safe_ending, it) },
                    checked = finding.id in state.maskedIds,
                    onCheckedChange = { onToggle(finding.id) },
                )
            }
            OsTextButton(
                text = stringResource(R.string.os_feature_sendto_impl_share_safe_original_action),
                onClick = onUseOriginal,
            )
        } else if (findings.isNotEmpty()) {
            OsTextButton(
                text = stringResource(R.string.os_feature_sendto_impl_share_safe_masked_action),
                onClick = onUseMasked,
            )
        }
        OsSwitchRow(
            title = stringResource(R.string.os_feature_sendto_impl_share_safe_check_title),
            checked = state.shareSafeCheck,
            onCheckedChange = onCheck,
        )
    }
}

/** The name a person sees for a kind of personal number, as a string resource. */
private fun piiKindLabel(kind: PiiKind): Int = when (kind) {
    PiiKind.PASSPORT_ZONE -> R.string.os_feature_sendto_impl_share_safe_kind_passport
    PiiKind.CARD_NUMBER -> R.string.os_feature_sendto_impl_share_safe_kind_card
    PiiKind.IBAN -> R.string.os_feature_sendto_impl_share_safe_kind_iban
    PiiKind.AADHAAR -> R.string.os_feature_sendto_impl_share_safe_kind_aadhaar
    PiiKind.US_SSN -> R.string.os_feature_sendto_impl_share_safe_kind_ssn
    PiiKind.INDIAN_PAN -> R.string.os_feature_sendto_impl_share_safe_kind_pan
    PiiKind.EMAIL -> R.string.os_feature_sendto_impl_share_safe_kind_email
    PiiKind.PHONE -> R.string.os_feature_sendto_impl_share_safe_kind_phone
    PiiKind.DATE_OF_BIRTH -> R.string.os_feature_sendto_impl_share_safe_kind_birth
}

@Composable
internal fun SheetLabel(text: String) {
    Text(
        text = text,
        color = OsTheme.colors.inkFaint,
        style = app.openscanner.core.designsystem.theme.AppType.sectionHeader,
        modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
    )
}

/** The page range: "All 12 pages" by default, with a free-text field for "2-5". */
@Composable
private fun RangeRow(
    state: ShareUiState,
    onText: (String) -> Unit,
    onClear: () -> Unit,
) {
    Column {
        SheetLabel(stringResource(R.string.os_feature_sendto_impl_pages_title))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (state.range == app.openscanner.core.domain.export.PageRange.All) {
                OsChip(
                    text = pluralStringResource(
                        R.plurals.os_feature_sendto_impl_pages_all,
                        state.pageCount,
                        state.pageCount,
                    ),
                    onClick = onClear,
                    selected = true,
                )
                Spacer(Modifier.width(8.dp))
                OsChip(
                    text = stringResource(R.string.os_feature_sendto_impl_pages_choose),
                    onClick = { onText("1") },
                )
            } else {
                androidx.compose.material3.OutlinedTextField(
                    value = state.rangeText,
                    onValueChange = onText,
                    singleLine = true,
                    label = { Text(stringResource(R.string.os_feature_sendto_impl_pages_range_hint)) },
                    modifier = Modifier.width(220.dp),
                )
                Spacer(Modifier.width(8.dp))
                OsIconButton(
                    icon = OsIcons.Close,
                    contentDescription = stringResource(R.string.os_feature_sendto_impl_pages_all_again),
                    onClick = onClear,
                )
            }
        }
    }
}

/** The size, which is the artifact's real length. */
@Composable
private fun SizeRow(state: ShareUiState) {
    val context = LocalContext.current
    val label = when {
        state.estimating -> {
            stringResource(R.string.os_feature_sendto_impl_size_estimating)
        }

        state.artifact != null -> {
            android.text.format.Formatter.formatShortFileSize(
                context,
                state.artifact.sizeBytes,
            )
        }

        else -> {
            "-"
        }
    }
    OsListRow(
        title = stringResource(R.string.os_feature_sendto_impl_size_title),
        modifier = Modifier.fillMaxWidth(),
        subtitle = label,
    )
}

/**
 * The board's `Size` row: `Original · Under 1 MB · Under 500 KB · Under 200 KB`.
 *
 * **`Original` is a chip and not an absent value**, which is the whole reason the state stores `null` and
 * renders it as `Original`: a chip row with nothing selected reads as "not chosen yet", and the board's default
 * is a real choice — keep the quality.
 *
 * The chips use [ChipTone.INK], like Search's filters and unlike the format row above them. That is the board's
 * own distinction: `Format` picks *what the file is* and its selected chip takes the accent, while `Size` is a
 * ceiling the user is negotiating with themselves. Two accent-filled chip rows on one sheet would leave neither
 * of them meaning anything.
 */
@Composable
private fun SizeTargetRow(selected: Long?, onSelect: (Long?) -> Unit) {
    val options = listOf(
        null to R.string.os_feature_sendto_impl_size_original,
        MEGABYTE to R.string.os_feature_sendto_impl_size_under_1mb,
        MEGABYTE / 2 to R.string.os_feature_sendto_impl_size_under_500kb,
        MEGABYTE / 5 to R.string.os_feature_sendto_impl_size_under_200kb,
    )
    Column(Modifier.fillMaxWidth()) {
        SheetLabel(stringResource(R.string.os_feature_sendto_impl_size_target_label))
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (bytes, label) ->
                OsChip(
                    text = stringResource(label),
                    onClick = { onSelect(bytes) },
                    selected = selected == bytes,
                    tone = ChipTone.INK,
                )
            }
        }
    }
}

/**
 * The presets for the format being exported, and a way to keep the current settings as one (M1 1.11-09, FR-PDF-006).
 *
 * The same chip style as the Size row above it: a preset is a ceiling and a quality negotiated once, and applying one moves
 * the format, the paper, the text layer and the Size row together. Saving asks for a name in the sheet itself, not in a
 * dialog, because the settings being saved are on the screen the person is looking at. A preset of the person's own can be
 * removed while it is the selected one.
 */
@Composable
private fun PresetRow(
    state: ShareUiState,
    onApply: (String) -> Unit,
    onSave: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    var naming by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    val selected = state.presets.firstOrNull { it.id == state.selectedPresetId }
    Column(Modifier.fillMaxWidth()) {
        SheetLabel(stringResource(R.string.os_feature_sendto_impl_presets_label))
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val context = LocalContext.current
            state.presetsForFormat.forEach { preset ->
                // "Email · ~1.2 MB": what this preset is likely to come to for this document, before it is built (1.11-09).
                val estimate = state.presetEstimates[preset.id]?.let { bytes ->
                    " · ~" + android.text.format.Formatter.formatShortFileSize(context, bytes)
                }.orEmpty()
                OsChip(
                    text = presetName(preset) + estimate,
                    onClick = { onApply(preset.id) },
                    selected = preset.id == state.selectedPresetId,
                    tone = ChipTone.INK,
                )
            }
            OsChip(
                text = stringResource(R.string.os_feature_sendto_impl_preset_save),
                onClick = { naming = !naming },
                selected = naming,
                tone = ChipTone.INK,
            )
            if (selected != null && !selected.isBuiltIn) {
                OsChip(
                    text = stringResource(R.string.os_feature_sendto_impl_preset_delete),
                    onClick = { onDelete(selected.id) },
                    tone = ChipTone.INK,
                )
            }
        }
        if (naming) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.material3.OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(MAX_PRESET_NAME) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.os_feature_sendto_impl_preset_name_hint)) },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                OsTextButton(
                    text = stringResource(R.string.os_feature_sendto_impl_preset_save_confirm),
                    enabled = name.isNotBlank(),
                    onClick = {
                        onSave(name)
                        name = ""
                        naming = false
                    },
                )
            }
        }
    }
}

@Composable
private fun presetName(preset: ExportPresets.Preset): String = preset.displayName ?: stringResource(
    when (preset.id) {
        "smallest" -> R.string.os_feature_sendto_impl_preset_smallest
        "email_5mb" -> R.string.os_feature_sendto_impl_preset_email_5mb
        "email_10mb" -> R.string.os_feature_sendto_impl_preset_email_10mb
        "print_quality" -> R.string.os_feature_sendto_impl_preset_print_quality
        "images_zip" -> R.string.os_feature_sendto_impl_preset_images_zip
        else -> R.string.os_feature_sendto_impl_preset_searchable_text
    },
)

private const val MAX_PRESET_NAME = 40

/**
 * The estimate card: the size in the board's type scale, and a bar showing how much of the ceiling it uses.
 *
 * The bar is only drawn when there **is** a ceiling, because a bar against no limit has no denominator —
 * drawing a full one beside `Original` would say "at the maximum" about a file with no maximum. The board shows
 * a bar because its own state has `Under 1 MB` selected.
 */
@Composable
private fun SizeEstimateCard(state: ShareUiState) {
    val context = LocalContext.current
    val label = when {
        state.estimating -> stringResource(R.string.os_feature_sendto_impl_size_estimating)

        state.artifact != null -> android.text.format.Formatter.formatShortFileSize(
            context,
            state.artifact.sizeBytes,
        )

        else -> "-"
    }
    val target = state.sizeTargetBytes
    val bytes = state.artifact?.sizeBytes
    val fraction = if (target != null && bytes != null) {
        (bytes.toFloat() / target).coerceIn(0f, 1f)
    } else {
        null
    }
    // Missed the ceiling. Computed with `bytes` already unwrapped, so the comparison is against a real length
    // rather than a nullable one — the earlier version of this line did not compile, which is the compiler
    // catching exactly the case where "how big is it" has no answer.
    val overTarget = state.artifact?.missedCap == true

    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(top = 16.dp, bottom = 8.dp)
            .clip(shape)
            .background(OsTheme.colors.card)
            .border(1.dp, OsTheme.colors.outline, shape)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = label,
                color = OsTheme.colors.ink,
                style = MaterialTheme.typography.titleLarge.tabular(),
            )
            Text(
                text = state.artifact?.takeIf { it.parts > 1 && target != null }?.let { parted ->
                    pluralStringResource(
                        R.plurals.os_feature_sendto_impl_parts_note,
                        parted.parts,
                        parted.parts,
                        android.text.format.Formatter.formatShortFileSize(context, target!!),
                    )
                } ?: stringResource(R.string.os_feature_sendto_impl_estimate_note),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (fraction != null) {
            Spacer(Modifier.width(16.dp))
            Box(
                Modifier
                    .width(96.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(OsTheme.shape.indicator))
                    .background(OsTheme.colors.outline),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction)
                        .height(4.dp)
                        .clip(RoundedCornerShape(OsTheme.shape.indicator))
                        // Over the ceiling the bar goes to `error` rather than simply maxing out: a user who
                        // chose 500 KB and got 1.9 MB needs to see that the target was missed, and a bar that
                        // stopped at full would look like it just fitted.
                        .background(
                            if (overTarget) OsTheme.colors.error else OsTheme.colors.ink,
                        ),
                )
            }
        }
    }
}

/** One mebibyte, and the ceilings the board offers are derived from it. */
private const val MEGABYTE = 1024L * 1024L

/**
 * Starts a print job for the PDF at [path] (M1 1.11-11).
 *
 * The framework's own preview and every installed print service do the rest: [PdfPrintAdapter] only streams the file.
 */
internal fun printPdf(context: android.content.Context, path: String, title: String) {
    val printManager = context.getSystemService(android.content.Context.PRINT_SERVICE) as? PrintManager ?: return
    val name = title.ifBlank { "OpenScanner" }
    printManager.print(name, PdfPrintAdapter(File(path), name), PrintAttributes.Builder().build())
}

/** The filename template the sheet resolves; kept so the caller can override it later (FR-SND-001). */
internal val defaultFilenameTemplate: String = FilenameTemplate.DEFAULT

/**
 * The route's document id, as the CreationExtras an assisted ViewModel reads.
 *
 * Built per call rather than remembered, so two documents cannot share an entry. See
 * DocumentScreen.asCreationExtras for the same helper in the document module � they are deliberately
 * separate rather than shared, because core:ui is the only thing these two modules have in common and
 * a CreationExtras helper there would be a third thing to keep in step.
 */
private fun DocumentId.asShareCreationExtras(): CreationExtras =
    MutableCreationExtras().apply { set(ShareViewModel.DOCUMENT_ID, this@asShareCreationExtras) }

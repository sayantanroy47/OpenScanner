// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.sendto.impl

import android.print.PrintAttributes
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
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
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.export.ExportDocument
import app.openscanner.core.domain.export.ExportFormat
import app.openscanner.core.domain.export.FilenameTemplate
import app.openscanner.core.model.DocumentId
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osAssistedViewModel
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
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val viewModel = osAssistedViewModel<ShareViewModel>(
        key = "share-${documentId.value}",
        extras = documentId.asShareCreationExtras(),
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    // The offscreen WebView a print job renders through, held for exactly as long as this screen is
    // composed. It lives here rather than in a static field because it is a View: a static one would
    // hold this Activity for the life of the process (lint's StaticFieldLeak).
    val printView = remember { mutableStateOf<WebView?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            printView.value?.destroy()
            printView.value = null
        }
    }

    // "Save to device" opens the system's create-document picker, so the user chooses the folder and
    // the app never needs a storage permission (FR-SND-001).
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(state.format.mimeType),
    ) { uri ->
        val artifact = state.artifact
        if (uri != null && artifact != null) {
            viewModel.onAction(ShareAction.MarkBusy)
            copyToUri(context, File(artifact.path), uri) { ok ->
                viewModel.onAction(
                    if (ok) {
                        ShareAction.DismissMessage
                    } else {
                        ShareAction.ExportFailed("save_failed")
                    },
                )
            }
        }
    }

    OsScreen(
        title = stringResource(R.string.os_feature_sendto_impl_title),
        subtitle = state.document?.title,
        modifier = modifier,
        trailing = {
            OsIconButton(
                icon = Icons.Filled.Close,
                contentDescription = stringResource(R.string.os_feature_sendto_impl_cd_close),
                onClick = onDismiss,
            )
        },
    ) { contentModifier ->
        Column(
            contentModifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding(),
        ) {
            FormatRow(
                selected = state.format,
                onSelect = { viewModel.onAction(ShareAction.SetFormat(it)) },
            )

            RangeRow(
                state = state,
                onText = { viewModel.onAction(ShareAction.SetRangeText(it)) },
                onClear = { viewModel.onAction(ShareAction.ClearRange) },
            )

            if (state.format == ExportFormat.PDF) {
                OsSwitchRow(
                    title = stringResource(R.string.os_feature_sendto_impl_searchable),
                    subtitle = stringResource(R.string.os_feature_sendto_impl_searchable_subtitle),
                    checked = state.includeTextLayer,
                    onCheckedChange = { viewModel.onAction(ShareAction.SetIncludeTextLayer(it)) },
                )
            }

            if (state.format == ExportFormat.PDF) {
                SizeTargetRow(
                    selected = state.sizeTargetBytes,
                    onSelect = { viewModel.onAction(ShareAction.SetSizeTarget(it)) },
                )
            }
            SizeEstimateCard(state)

            state.messageKey?.let { key ->
                Text(
                    text = stringResource(
                        when (key) {
                            "save_failed" -> {
                                R.string.os_feature_sendto_impl_save_failed
                            }

                            // The share button's own precondition. Saying "the export failed" about a
                            // file that was built correctly would send the user looking for free space.
                            "no_apps" -> {
                                R.string.os_feature_sendto_impl_no_apps
                            }

                            else -> {
                                R.string.os_feature_sendto_impl_export_failed
                            }
                        },
                    ),
                    color = OsTheme.colors.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_sendto_impl_share),
                    enabled = state.canExport && state.artifact != null,
                    onClick = {
                        val artifact = state.artifact ?: return@OsPrimaryButton
                        val files = ShareIntents.filesOf(artifact)
                        if (!ShareIntents.hasReceiver(context, artifact, files)) {
                            viewModel.onAction(ShareAction.ExportFailed("no_apps"))
                        } else {
                            context.startActivity(ShareIntents.chooser(context, artifact, files))
                        }
                    },
                )
                Spacer(Modifier.width(10.dp))
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_sendto_impl_save),
                    enabled = state.canExport && state.artifact != null,
                    onClick = {
                        val artifact = state.artifact ?: return@OsSecondaryButton
                        saveLauncher.launch(artifact.displayName)
                    },
                )
            }

            // Printing a PDF goes through Android's print framework, which is what gives the user the
            // system's print preview and every installed print service without the app knowing any of
            // them (FR-SND-001).
            if (state.format == ExportFormat.PDF) {
                OsTextButton(
                    text = stringResource(R.string.os_feature_sendto_impl_print),
                    enabled = state.canExport && state.artifact != null,
                    onClick = {
                        val artifact = state.artifact ?: return@OsTextButton
                        printView.value = printPdf(context, artifact.path)
                    },
                    modifier = Modifier.padding(start = 12.dp),
                )
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}

/** The format segmented control; unavailable formats are simply absent (FR-SND-001). */
@Composable
private fun FormatRow(selected: ExportFormat, onSelect: (ExportFormat) -> Unit) {
    val options = listOf(
        ExportFormat.PDF,
        ExportFormat.JPG,
        ExportFormat.ZIP,
        ExportFormat.LONG_IMAGE,
        ExportFormat.TXT,
    )
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text(
            text = stringResource(R.string.os_feature_sendto_impl_format_title).uppercase(),
            color = OsTheme.colors.inkFaint,
            style = app.openscanner.core.designsystem.theme.AppType.sectionHeader,
        )
        OsSegmentedControl(
            options = options,
            selected = selected,
            onSelect = onSelect,
            label = { format ->
                stringResource(
                    when (format) {
                        ExportFormat.PDF -> R.string.os_feature_sendto_impl_format_pdf
                        ExportFormat.JPG -> R.string.os_feature_sendto_impl_format_jpg
                        ExportFormat.ZIP -> R.string.os_feature_sendto_impl_format_zip
                        ExportFormat.LONG_IMAGE -> R.string.os_feature_sendto_impl_format_long_image
                        ExportFormat.TXT -> R.string.os_feature_sendto_impl_format_txt
                    },
                )
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** The page range: "All 12 pages" by default, with a free-text field for "2-5". */
@Composable
private fun RangeRow(
    state: ShareUiState,
    onText: (String) -> Unit,
    onClear: () -> Unit,
) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
        Text(
            text = stringResource(R.string.os_feature_sendto_impl_pages_title).uppercase(),
            color = OsTheme.colors.inkFaint,
            style = app.openscanner.core.designsystem.theme.AppType.sectionHeader,
        )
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
            } else {
                androidx.compose.material3.OutlinedTextField(
                    value = state.rangeText,
                    onValueChange = onText,
                    singleLine = true,
                    label = { Text(stringResource(R.string.os_feature_sendto_impl_pages_range_hint)) },
                    modifier = Modifier.width(220.dp),
                )
                Spacer(Modifier.width(8.dp))
                OsChip(text = "x", onClick = onClear)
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
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            text = stringResource(R.string.os_feature_sendto_impl_size_target_label),
            color = OsTheme.colors.inkMuted,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp),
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
    val overTarget = target != null && bytes != null && bytes > target

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(OsTheme.shape.card))
            .background(OsTheme.colors.surface)
            .padding(16.dp),
    ) {
        Text(
            text = label,
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.headlineSmall,
        )
        if (fraction != null) {
            Spacer(Modifier.height(10.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(OsTheme.shape.indicator))
                    .background(OsTheme.colors.outline),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction)
                        .height(6.dp)
                        .clip(RoundedCornerShape(OsTheme.shape.indicator))
                        // Over the ceiling the bar goes to `error` rather than simply maxing out: a user who
                        // chose 500 KB and got 1.9 MB needs to see that the target was missed, and a bar that
                        // stopped at full would look like it just fitted.
                        .background(
                            if (overTarget) OsTheme.colors.error else OsTheme.colors.accent,
                        ),
                )
            }
        }
    }
}

/** One mebibyte, and the ceilings the board offers are derived from it. */
private const val MEGABYTE = 1024L * 1024L

/** Copies an exported artifact into the URI the user picked. */
internal fun copyToUri(
    context: android.content.Context,
    source: File,
    target: android.net.Uri,
    onDone: (Boolean) -> Unit,
) {
    runCatching {
        val output = context.contentResolver.openOutputStream(target)
            ?: error("Could not open $target")
        output.use { out ->
            if (source.isDirectory) {
                // A JPG export is a directory; saving "it" means saving each page as its own file is
                // not possible through one URI, so the first page stands in and the sheet's ZIP
                // format is the honest way to save a multi-page image export.
                val first = source.listFiles()?.sortedBy { it.name }?.firstOrNull()
                    ?: error("Empty export directory")
                first.inputStream().use { input -> input.copyTo(out) }
            } else {
                source.inputStream().use { input -> input.copyTo(out) }
            }
            out.flush()
        }
        true
    }.onSuccess(onDone).onFailure { onDone(false) }
}

/**
 * Starts a print job for the PDF at [path] and returns the offscreen `WebView` the job renders
 * through.
 *
 * `PrintManager` needs a `PrintDocumentAdapter`; `WebView.createPrintDocumentAdapter` is the one the
 * framework provides for a local PDF without writing an adapter by hand, and it gives the user the
 * system's own preview.
 *
 * The caller owns the returned view and must keep it alive for as long as the job runs: it is a
 * `View`, so it holds the Activity's context and may not be parked in a static field, where it would
 * outlive every screen in the app. Task 1.11-11 replaces this whole path with a `PdfPrintAdapter`
 * that streams the file and needs no `WebView` at all.
 */
internal fun printPdf(context: android.content.Context, path: String): WebView? {
    val printManager = context.getSystemService(android.content.Context.PRINT_SERVICE) as? PrintManager
        ?: return null
    return WebView(context).apply {
        // The file is the app's own export, so allowing it is not a trust decision.
        settings.allowFileAccess = true
        webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                val adapter = view?.createPrintDocumentAdapter("OpenScanner") ?: return
                printManager.print(
                    "OpenScanner",
                    adapter,
                    PrintAttributes.Builder()
                        .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                        .build(),
                )
            }
        }
        loadUrl("file://$path")
    }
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

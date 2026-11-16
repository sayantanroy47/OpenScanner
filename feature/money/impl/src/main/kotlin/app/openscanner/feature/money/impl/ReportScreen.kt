// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.money.impl

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.common.OsDates
import app.openscanner.core.designsystem.component.ChipTone
import app.openscanner.core.designsystem.component.OsChip
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSegmentedControl
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.money.LedgerFormat
import app.openscanner.core.ui.OsWorkbenchListFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** The MIME type a report of [format] is shared as. */
internal fun mimeOf(format: LedgerFormat): String = when (format) {
    LedgerFormat.CSV -> "text/csv"
    LedgerFormat.XLSX -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    LedgerFormat.PDF -> "application/pdf"
}

/**
 * Copies the report at [path] into the document the person chose. False when either side cannot be read or written.
 */
private fun copyToDocument(context: Context, path: String, target: Uri): Boolean = runCatching {
    context.contentResolver.openOutputStream(target)?.use { output ->
        File(path).inputStream().use { input -> input.copyTo(output) }
    } != null
}.getOrDefault(false)

/**
 * The expense report (M2 6.2-04, FR-AI-012): a period and categories, the totals they give, and the export of the report.
 *
 * The totals on this screen are the ledger's totals for the same period. Each export is written into the share folder and then offered
 * for sharing; nothing leaves the device until the person picks a receiver.
 */
@Composable
fun ReportScreen(viewModel: ReportViewModel, onBack: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val locale = remember { Locale.getDefault() }
    val labels = reportLabels()
    val uncategorised = stringResource(R.string.os_feature_money_impl_category_none)
    val report = state.report
    val scope = rememberCoroutineScope()
    var saveFailed by remember { mutableStateOf(false) }
    val exportedNow = state.exported
    // The copy goes where the person chooses in the system's Save dialog, not only to the share sheet (A12c-217).
    val saver = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(exportedNow?.let { mimeOf(it.format) } ?: "*/*"),
    ) { target: Uri? ->
        val source = exportedNow?.path
        if (target != null && source != null) {
            scope.launch {
                saveFailed = !withContext(Dispatchers.IO) { copyToDocument(context, source, target) }
            }
        }
    }

    OsWorkbenchListFrame(
        title = stringResource(R.string.os_feature_money_impl_report_title),
        onBack = onBack,
        meta = stringResource(
            R.string.os_feature_money_impl_report_range,
            OsDates.date(state.range.from),
            OsDates.date(state.range.to),
        ),
    ) { modifier ->
        Column(
            modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OsSegmentedControl(
                options = MoneyPeriod.entries.toList(),
                selected = state.period,
                onSelect = viewModel::pickPeriod,
                label = { periodLabel(it) },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )

            OsSectionHeader(text = stringResource(R.string.os_feature_money_impl_report_limit))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OsChip(
                    text = stringResource(R.string.os_feature_money_impl_report_all),
                    selected = state.selected.isEmpty(),
                    onClick = { viewModel.clearCategories() },
                    tone = ChipTone.INK,
                )
                state.categories.forEach { category ->
                    OsChip(
                        text = categoryLabel(category),
                        selected = category.id in state.selected,
                        onClick = { viewModel.toggleCategory(category.id) },
                        tone = ChipTone.INK,
                    )
                }
            }

            if (report != null) {
                if (report.count == 0) {
                    Text(
                        text = stringResource(R.string.os_feature_money_impl_report_empty),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    Text(
                        text = pluralStringResource(R.plurals.os_feature_money_impl_count, report.count, report.count),
                        color = OsTheme.colors.inkMuted,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                if (report.totalsByCurrency.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.os_feature_money_impl_totals),
                        style = MaterialTheme.typography.labelLarge,
                        color = OsTheme.colors.inkMuted,
                    )
                }
                report.totalsByCurrency.forEach { (currency, total) ->
                    Text(
                        text = MoneyFormat.display(total, currency, locale),
                        style = MaterialTheme.typography.headlineSmall,
                        color = OsTheme.colors.ink,
                    )
                }
                report.byCategory.forEach { category ->
                    // The name the person's language shows: a built-in category is read from its string resource, not the stored English.
                    val name = state.categories.firstOrNull { it.id == category.categoryId }
                        ?.let { categoryLabel(context, it) }
                        ?: uncategorised
                    category.totalsByCurrency.forEach { (currency, total) ->
                        Text(
                            text = "$name · ${MoneyFormat.display(total, currency, locale)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = OsTheme.colors.ink,
                        )
                    }
                }
            }

            OsChip(
                text = stringResource(R.string.os_feature_money_impl_report_receipts),
                selected = state.includeReceipts,
                onClick = { viewModel.setIncludeReceipts(!state.includeReceipts) },
                tone = ChipTone.INK,
            )
            OsSectionHeader(text = stringResource(R.string.os_feature_money_impl_report_export))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LedgerFormat.entries.forEach { format ->
                    OsSecondaryButton(
                        text = stringResource(
                            when (format) {
                                LedgerFormat.CSV -> R.string.os_feature_money_impl_export_csv
                                LedgerFormat.XLSX -> R.string.os_feature_money_impl_export_xlsx
                                LedgerFormat.PDF -> R.string.os_feature_money_impl_export_pdf
                            },
                        ),
                        enabled = report != null && report.count > 0 && !state.exporting,
                        onClick = {
                            viewModel.export(
                                format = format,
                                labels = labels,
                                displayName = { category -> categoryLabel(context, category) },
                                uncategorised = uncategorised,
                            )
                        },
                    )
                }
            }
            if (state.exporting) {
                Text(
                    text = stringResource(R.string.os_feature_money_impl_report_busy),
                    color = OsTheme.colors.inkMuted,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (state.exportFailed) {
                Text(
                    text = stringResource(R.string.os_feature_money_impl_export_failed),
                    color = OsTheme.colors.accent,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            state.exported?.let { exported ->
                Text(
                    text = stringResource(R.string.os_feature_money_impl_export_ready),
                    color = OsTheme.colors.ink,
                    style = MaterialTheme.typography.labelLarge,
                )
                OsPrimaryButton(
                    text = stringResource(R.string.os_feature_money_impl_export_share),
                    onClick = {
                        startIfHandled(context, shareIntent(context, exported.path, mimeOf(exported.format)))
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                OsSecondaryButton(
                    text = stringResource(R.string.os_feature_money_impl_export_save_files),
                    onClick = {
                        saveFailed = false
                        saver.launch(File(exported.path).name)
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (saveFailed) {
                Text(
                    text = stringResource(R.string.os_feature_money_impl_export_save_failed),
                    color = OsTheme.colors.accent,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

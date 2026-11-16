// SPDX-License-Identifier: AGPL-3.0-or-later
@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.openscanner.feature.rules.impl

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsDivider
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsSkeletonRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.rules.AutomationLogLine
import app.openscanner.core.domain.rules.UndoResult
import app.openscanner.core.model.CopyQueued
import app.openscanner.core.model.RuleLogEntry
import app.openscanner.core.model.RuleLogStatus
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osViewModel

/** The one log, bound to its view model. */
@Composable
fun AutomationLogDestination(onBack: () -> Unit) {
    val viewModel = osViewModel<AutomationLogViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val undoHost = LocalUndoHost.current
    val resources = LocalResources.current
    CompositionLocalProvider(LocalProfileNames provides state.profileNames) {
        AutomationLogContent(
            state = state,
            onUndo = { entry ->
                viewModel.undo(
                    entry,
                    onResult = { result -> undoHost?.show(resources.getString(undoMessageRes(result))) },
                    onFailed = { undoHost?.show(resources.getString(R.string.os_feature_rules_impl_undo_failed)) },
                )
            },
            onApply = { entry ->
                viewModel.apply(entry, onFailed = { undoHost?.show(resources.getString(R.string.os_feature_rules_impl_apply_failed)) })
            },
            onDismiss = { entry ->
                viewModel.dismiss(entry, onFailed = { undoHost?.show(resources.getString(R.string.os_feature_rules_impl_dismiss_failed)) })
            },
            onOpenRun = viewModel::openRun,
            onBack = onBack,
        )
    }
}

/**
 * What an Undo says when it is done (R.7). "Undone" is the past of Undo (the glossary); a name the person set since is kept, and said
 * so. An entry that could not be undone, or was already gone, is not called undone.
 */
internal fun undoMessageRes(result: UndoResult): Int = when (result) {
    is UndoResult.Undone -> if (result.kept > 0) R.string.os_feature_rules_impl_undone_kept else R.string.os_feature_rules_impl_undone
    UndoResult.NotUndoable, UndoResult.NotFound -> R.string.os_feature_rules_impl_undo_failed
}

/** The log as drawn (R.7): newest first, each line what one automation did, with Undo, Apply and Dismiss where they apply. */
@Composable
fun AutomationLogContent(
    state: AutomationLogState,
    onUndo: (RuleLogEntry) -> Unit,
    onApply: (RuleLogEntry) -> Unit,
    onDismiss: (RuleLogEntry) -> Unit,
    onOpenRun: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OsScreen(
        title = stringResource(R.string.os_feature_rules_impl_log_title),
        onBack = onBack,
        titleStyle = MaterialTheme.typography.headlineSmall,
        modifier = modifier.fillMaxSize(),
    ) { inner ->
        when {
            state.loading -> Column(inner.padding(horizontal = 18.dp)) { repeat(LOADING_ROWS) { OsSkeletonRow(leading = false) } }

            state.lines.isEmpty() -> OsEmptyState(
                title = stringResource(R.string.os_feature_rules_impl_log_empty_title),
                message = stringResource(R.string.os_feature_rules_impl_log_empty_message),
                modifier = inner.padding(16.dp),
            )

            else -> LazyColumn(inner.fillMaxSize()) {
                items(items = state.lines, key = { it.key }) { line ->
                    when (line) {
                        is AutomationLogLine.Changed -> EntryRow(
                            entry = line.entry,
                            onUndo = { onUndo(line.entry) },
                            onApply = { onApply(line.entry) },
                            onDismiss = { onDismiss(line.entry) },
                            onOpenRun = onOpenRun,
                        )

                        is AutomationLogLine.CopiesMade -> OsListRow(
                            title = line.run.recipeName.ifBlank { stringResource(R.string.os_feature_rules_impl_log_copies_unnamed) },
                            subtitle = stringResource(
                                if (line.run.finished) {
                                    R.string.os_feature_rules_impl_log_copies_done
                                } else {
                                    R.string.os_feature_rules_impl_log_copies_working
                                },
                                formatTime(line.run.createdAt),
                            ),
                            leading = OsIcons.Pages,
                            onClick = { onOpenRun(line.run.id) },
                        )
                    }
                    OsDivider()
                }
            }
        }
    }
}

@Composable
private fun EntryRow(
    entry: RuleLogEntry,
    onUndo: () -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit,
    onOpenRun: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(
            text = stringResource(R.string.os_feature_rules_impl_log_line, entry.ruleName, entry.documentTitle),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = stringResource(R.string.os_feature_rules_impl_log_when, statusLabel(entry.status), formatTime(entry.at)),
            color = OsTheme.colors.inkFaint,
            style = MaterialTheme.typography.bodySmall,
        )
        entry.changes.forEach { change ->
            Text(
                text = changeLabel(change),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        // A row of buttons that wraps: at 200 % font the three or four labels do not fit one line (A11e).
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            when {
                entry.status == RuleLogStatus.HELD -> {
                    OsTextButton(text = stringResource(R.string.os_feature_rules_impl_log_apply), onClick = onApply)
                    OsTextButton(text = stringResource(R.string.os_feature_rules_impl_log_dismiss), onClick = onDismiss)
                }

                entry.undoable -> {
                    OsTextButton(text = stringResource(R.string.os_feature_rules_impl_log_undo), onClick = onUndo)
                }
            }
            entry.changes.filterIsInstance<CopyQueued>().firstOrNull()?.let { copy ->
                OsTextButton(text = stringResource(R.string.os_feature_rules_impl_log_open_run), onClick = { onOpenRun(copy.runId) })
            }
        }
    }
}

private const val LOADING_ROWS = 4

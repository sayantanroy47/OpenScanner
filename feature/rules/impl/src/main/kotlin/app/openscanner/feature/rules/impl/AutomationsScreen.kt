// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.rules.impl

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.common.OsDates
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsMenuButton
import app.openscanner.core.designsystem.component.OsMenuDivider
import app.openscanner.core.designsystem.component.OsMenuItem
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSkeletonRow
import app.openscanner.core.designsystem.component.OsTextButton
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.motion.OsSpringSwitch
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.recipe.RecipeProblem
import app.openscanner.core.domain.rules.AutomationStats
import app.openscanner.core.model.Automation
import app.openscanner.core.model.AutomationTrigger
import app.openscanner.core.ui.LocalUndoHost
import app.openscanner.core.ui.OsScreen
import app.openscanner.core.ui.osViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Automations screen (Milestone R, R.7, A2), bound to its view model. [documentIds] are the documents it was opened for (a
 * Library selection, or the document being shared): "I tap Run" automations then offer to run on them.
 */
@Composable
fun AutomationsDestination(documentIds: List<String>, onBack: () -> Unit) {
    val viewModel = osViewModel<AutomationsViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val trashed by viewModel.trashed.collectAsStateWithLifecycle()
    val undoHost = LocalUndoHost.current
    val resources = LocalResources.current
    val context = LocalContext.current
    val undoLabel = stringResource(app.openscanner.core.ui.R.string.os_core_ui_action_undo)
    // A deleted automation goes at once, to Trash, and the snackbar holds Undo for 8 seconds (Y1 + Y2).
    LaunchedEffect(trashed) {
        val went = trashed ?: return@LaunchedEffect
        undoHost?.showUndo(resources.getString(R.string.os_feature_rules_impl_deleted, snackbarName(went.name)), undoLabel) {
            viewModel.putBack(went.itemId)
        }
        viewModel.undoOffered()
    }
    LaunchedEffect(state.messageToken) {
        val message = state.message ?: return@LaunchedEffect
        undoHost?.show(resources.getString(messageRes(message)))
        viewModel.messageShown()
    }
    // Reading and writing a file can wait on a cloud-backed provider, so it runs off the main thread.
    val scope = rememberCoroutineScope()
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch { viewModel.import(withContext(Dispatchers.IO) { readAutomationFile(context, uri) }) }
        }
    }
    val pending = state.pendingExport
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(JSON_MIME)) { uri: Uri? ->
        val file = state.pendingExport
        when {
            // Closing the picker without a file is not a failure: nothing is said (A11c-040).
            uri == null -> {
                viewModel.exportCancelled()
            }

            file == null -> {
                viewModel.exportFinished(written = false)
            }

            else -> {
                scope.launch {
                    viewModel.exportFinished(withContext(Dispatchers.IO) { writeAutomationFile(context, uri, file.text) })
                }
            }
        }
    }
    LaunchedEffect(pending?.token) {
        // The picker opens once per export: a recomposition after a rotation must not open a second one.
        val file = pending ?: return@LaunchedEffect
        if (file.token != state.launchedExportToken) {
            viewModel.exportLaunched(file.token)
            exporter.launch(file.fileName)
        }
    }
    CompositionLocalProvider(LocalProfileNames provides state.names.profileNames) {
        AutomationsContent(
            state = state,
            documentIds = documentIds,
            onBack = onBack,
            onEnabled = viewModel::setEnabled,
            onRun = { viewModel.run(it, documentIds) },
            onOpen = viewModel::open,
            onMove = viewModel::move,
            onShareFile = viewModel::export,
            onDelete = viewModel::delete,
            onNew = { viewModel.openNew(runByHand = documentIds.isNotEmpty()) },
            onLog = viewModel::openLog,
            onOtherApps = viewModel::openOtherApps,
            onOtherAppsEnabled = viewModel::setOtherApps,
            onImport = { importer.launch(arrayOf(JSON_MIME, ANY_MIME)) },
            onDismissProblems = viewModel::dismissProblems,
            onOpenTrash = viewModel::openTrash,
        )
    }
}

/** The list as drawn: stateless, so a screenshot can draw any list. */
@Composable
fun AutomationsContent(
    state: AutomationsUiState,
    documentIds: List<String>,
    onBack: () -> Unit,
    onEnabled: (Automation, Boolean) -> Unit,
    onRun: (Automation) -> Unit,
    onOpen: (Automation) -> Unit,
    onMove: (Automation, Int) -> Unit,
    onShareFile: (Automation) -> Unit,
    onDelete: (Automation) -> Unit,
    onNew: () -> Unit,
    onLog: () -> Unit,
    onOtherApps: () -> Unit,
    onOtherAppsEnabled: (Boolean) -> Unit,
    onImport: () -> Unit,
    onDismissProblems: () -> Unit,
    onOpenTrash: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val words = rememberSentenceWords(state.names.folders, state.names.tags, state.names.categories)
    OsScreen(
        title = stringResource(R.string.os_feature_rules_impl_automations_title),
        subtitle = stringResource(R.string.os_feature_rules_impl_automations_intro),
        onBack = onBack,
        padNavigationBar = false,
        modifier = modifier.fillMaxSize(),
        trailing = {
            OsIconButton(
                icon = OsIcons.ListView,
                contentDescription = stringResource(R.string.os_feature_rules_impl_log_title),
                onClick = onLog,
            )
            OsMenuButton(contentDescription = stringResource(R.string.os_feature_rules_impl_automations_menu)) {
                OsMenuItem(label = stringResource(R.string.os_feature_rules_impl_import), onClick = onImport, icon = OsIcons.Download)
                OsMenuItem(label = stringResource(R.string.os_feature_rules_impl_open_trash), onClick = onOpenTrash, icon = OsIcons.Delete)
            }
        },
    ) { inner ->
        // The last card scrolls clear of New, which stands on the navigation bar: 120 dp for the button, and the bar under it (N1).
        val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        Box(inner.fillMaxSize()) {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 120.dp + navigationBar),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (documentIds.isNotEmpty()) {
                    item(key = "chosen") {
                        Text(
                            text = pluralStringResource(
                                R.plurals.os_feature_rules_impl_chosen_documents,
                                documentIds.size,
                                documentIds.size,
                            ),
                            color = OsTheme.colors.inkMuted,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                if (state.importProblems.isNotEmpty()) {
                    item(key = "problems") { ImportProblems(state.importProblems, onDismissProblems) }
                }
                when {
                    state.loading -> items(SKELETON_ROWS) { OsSkeletonRow(leading = false) }

                    state.rows.isEmpty() -> item(key = "empty") {
                        OsEmptyState(
                            title = stringResource(R.string.os_feature_rules_impl_empty_title),
                            message = stringResource(R.string.os_feature_rules_impl_empty_message),
                        )
                    }

                    else -> itemsIndexed(items = state.rows, key = { _, row -> row.automation.id.value }) { index, row ->
                        AutomationCard(
                            row = row,
                            sentence = AutomationSentence.render(row.automation, words),
                            documentCount = documentIds.size,
                            first = index == 0,
                            last = index == state.rows.lastIndex,
                            onEnabled = { onEnabled(row.automation, it) },
                            onRun = { onRun(row.automation) },
                            onOpen = { onOpen(row.automation) },
                            onMove = { onMove(row.automation, it) },
                            onShareFile = { onShareFile(row.automation) },
                            onDelete = { onDelete(row.automation) },
                        )
                    }
                }
                item(key = "other-apps") {
                    OtherAppsCard(
                        sentence = AutomationSentence.otherApps(words),
                        on = state.otherAppsOn,
                        onOpen = onOtherApps,
                        onEnabled = onOtherAppsEnabled,
                    )
                }
                if (state.inTrash > 0) {
                    item(key = "trash") {
                        OsListRow(
                            title = stringResource(R.string.os_feature_rules_impl_trash_link),
                            subtitle = pluralStringResource(R.plurals.os_feature_rules_impl_trash_link_count, state.inTrash, state.inTrash),
                            leading = OsIcons.Delete,
                            onClick = onOpenTrash,
                        )
                    }
                }
            }
            OsPrimaryButton(
                text = stringResource(R.string.os_feature_rules_impl_new),
                onClick = onNew,
                icon = OsIcons.Add,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 18.dp, bottom = 18.dp),
            )
        }
    }
}

/** One automation: its sentence, how often it ran, and On or Run on…; tap it to change it. */
@Composable
private fun AutomationCard(
    row: AutomationRow,
    sentence: List<Span>,
    documentCount: Int,
    first: Boolean,
    last: Boolean,
    onEnabled: (Boolean) -> Unit,
    onRun: () -> Unit,
    onOpen: () -> Unit,
    onMove: (Int) -> Unit,
    onShareFile: () -> Unit,
    onDelete: () -> Unit,
) {
    val automation = row.automation
    val shape = RoundedCornerShape(OsTheme.shape.card)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(OsTheme.colors.card)
            .border(1.dp, OsTheme.colors.outline, shape)
            .padding(start = 16.dp, top = 14.dp, end = 4.dp, bottom = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            SentenceText(
                sentence,
                Modifier
                    .weight(1f)
                    .padding(top = 4.dp)
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.os_feature_rules_impl_edit), onClick = onOpen),
            )
            OsMenuButton(contentDescription = stringResource(R.string.os_feature_rules_impl_card_menu, automation.name)) {
                OsMenuItem(label = stringResource(R.string.os_feature_rules_impl_edit), onClick = onOpen, icon = OsIcons.Edit)
                if (automation.runsByItself) {
                    OsMenuItem(
                        label = stringResource(R.string.os_feature_rules_impl_move_up),
                        onClick = { onMove(-1) },
                        icon = OsIcons.ChevronUp,
                        enabled = !first,
                    )
                    OsMenuItem(
                        label = stringResource(R.string.os_feature_rules_impl_move_down),
                        onClick = { onMove(1) },
                        icon = OsIcons.ChevronDown,
                        enabled = !last,
                    )
                }
                OsMenuItem(label = stringResource(R.string.os_feature_rules_impl_share_file), onClick = onShareFile, icon = OsIcons.Share)
                OsMenuDivider()
                OsMenuItem(
                    label = stringResource(R.string.os_feature_rules_impl_delete),
                    onClick = onDelete,
                    icon = OsIcons.Delete,
                    danger = true,
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = statsText(row.stats, automation),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            if (automation.trigger is AutomationTrigger.Manual) {
                OsSecondaryButton(
                    text = if (documentCount > 0) {
                        pluralStringResource(R.plurals.os_feature_rules_impl_run_on_count, documentCount, documentCount)
                    } else {
                        stringResource(R.string.os_feature_rules_impl_run_on)
                    },
                    onClick = onRun,
                    icon = OsIcons.Sliders,
                )
            } else {
                val label = stringResource(R.string.os_feature_rules_impl_switch_label, automation.name)
                OsSpringSwitch(
                    checked = automation.enabled,
                    onCheckedChange = onEnabled,
                    modifier = Modifier.semantics { contentDescription = label },
                )
            }
        }
    }
}

/** "When Tasker, MacroDroid or Automate asks…": the other apps' trigger, with its switch; tap it for the key and the events. */
@Composable
private fun OtherAppsCard(sentence: List<Span>, on: Boolean, onOpen: () -> Unit, onEnabled: (Boolean) -> Unit) {
    val shape = RoundedCornerShape(OsTheme.shape.card)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(OsTheme.colors.card)
            .border(1.dp, OsTheme.colors.outline, shape)
            .padding(start = 16.dp, top = 14.dp, end = 12.dp, bottom = 6.dp),
    ) {
        SentenceText(
            sentence,
            Modifier.clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.os_feature_rules_impl_other_apps_open),
                onClick = onOpen,
            ),
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.os_feature_rules_impl_other_apps_meta),
                color = OsTheme.colors.inkFaint,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            val label = stringResource(R.string.os_feature_rules_impl_other_apps_switch)
            OsSpringSwitch(checked = on, onCheckedChange = onEnabled, modifier = Modifier.semantics { contentDescription = label })
        }
    }
}

@Composable
private fun ImportProblems(problems: List<RecipeProblem>, onDismiss: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(
            text = stringResource(R.string.os_feature_rules_impl_import_problems),
            color = OsTheme.colors.ink,
            style = MaterialTheme.typography.titleSmall,
        )
        problems.forEach { problem ->
            Text(
                text = importProblemLabel(problem),
                color = OsTheme.colors.inkMuted,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        OsTextButton(
            text = stringResource(R.string.os_feature_rules_impl_import_problems_done),
            onClick = onDismiss,
        )
    }
}

/** One reason a file did not import, in words a person can act on. */
@Composable
internal fun importProblemLabel(problem: RecipeProblem): String = when (problem) {
    RecipeProblem.NotJson -> stringResource(R.string.os_feature_rules_impl_import_not_file)
    is RecipeProblem.WrongSchema -> stringResource(R.string.os_feature_rules_impl_import_not_file)
    is RecipeProblem.UnsupportedVersion -> stringResource(R.string.os_feature_rules_impl_import_newer)
    RecipeProblem.NoName -> stringResource(R.string.os_feature_rules_impl_import_no_name)
    is RecipeProblem.NameTooLong -> stringResource(R.string.os_feature_rules_impl_import_name_long)
    RecipeProblem.NoSteps -> stringResource(R.string.os_feature_rules_impl_problem_no_steps)
    is RecipeProblem.TooManySteps -> stringResource(R.string.os_feature_rules_impl_problem_too_many)
    is RecipeProblem.UnknownStep -> stringResource(R.string.os_feature_rules_impl_import_unknown_step, problem.index + 1)
    is RecipeProblem.BadStepParams -> stringResource(R.string.os_feature_rules_impl_problem_settings, problem.index + 1)
}

/** "Ran 14 times · 20 Oct 2026, 09:12", or "Not run yet", or "Off" for an automation that is switched off. */
@Composable
private fun statsText(stats: AutomationStats, automation: Automation): String {
    val last = stats.lastAt
    return when {
        last == null -> stringResource(R.string.os_feature_rules_impl_not_run_yet)

        else -> stringResource(
            R.string.os_feature_rules_impl_stats,
            pluralStringResource(R.plurals.os_feature_rules_impl_ran_times, stats.runs, stats.runs),
            formatTime(last),
        )
    }.let { if (automation.runsByItself && !automation.enabled) stringResource(R.string.os_feature_rules_impl_off_meta, it) else it }
}

private fun messageRes(message: AutomationsMessage): Int = when (message) {
    AutomationsMessage.IMPORTED -> R.string.os_feature_rules_impl_imported
    AutomationsMessage.IMPORT_REJECTED -> R.string.os_feature_rules_impl_import_rejected
    AutomationsMessage.IMPORT_UNREADABLE -> R.string.os_feature_rules_impl_import_unreadable
    AutomationsMessage.IMPORT_FAILED -> R.string.os_feature_rules_impl_import_failed
    AutomationsMessage.EXPORTED -> R.string.os_feature_rules_impl_exported
    AutomationsMessage.EXPORT_FAILED -> R.string.os_feature_rules_impl_export_failed
    AutomationsMessage.CHANGE_FAILED -> R.string.os_feature_rules_impl_change_failed
    AutomationsMessage.DELETE_FAILED -> R.string.os_feature_rules_impl_delete_failed
    AutomationsMessage.LOAD_FAILED -> R.string.os_feature_rules_impl_list_load_failed
}

/** A run's time, the app's one way of writing a day and a time: the date, then the clock, in the phone's language. */
internal fun formatTime(epochMillis: Long): String {
    val time = OsDates.at(epochMillis)
    return "${OsDates.date(time.toLocalDate())}, ${OsDates.clock(time)}"
}

private const val SKELETON_ROWS = 3
private const val JSON_MIME = "application/json"
private const val ANY_MIME = "*/*"

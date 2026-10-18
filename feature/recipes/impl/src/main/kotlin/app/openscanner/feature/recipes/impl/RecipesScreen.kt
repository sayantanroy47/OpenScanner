// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.recipes.impl

import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.openscanner.core.designsystem.component.OsEmptyState
import app.openscanner.core.designsystem.component.OsIconButton
import app.openscanner.core.designsystem.component.OsListRow
import app.openscanner.core.designsystem.component.OsPrimaryButton
import app.openscanner.core.designsystem.component.OsSecondaryButton
import app.openscanner.core.designsystem.component.OsSectionHeader
import app.openscanner.core.designsystem.component.OsSnackbarHost
import app.openscanner.core.designsystem.component.rememberUndoHost
import app.openscanner.core.designsystem.icon.OsIcons
import app.openscanner.core.designsystem.theme.OsTheme
import app.openscanner.core.domain.recipe.RecipeRunRow
import app.openscanner.core.ui.osViewModel

/**
 * The saved recipes and the recent runs (FR-WFL-003, phase 5.5). With [documentIds] chosen (from the library's selection), a tap on a recipe
 * starts a run on those documents; otherwise a tap opens the recipe for editing. Recipes can be imported and exported as JSON, and a deleted
 * recipe comes back through Undo.
 */
@Composable
fun RecipesScreen(
    documentIds: List<String>,
    onBack: () -> Unit,
    onEditRecipe: (String?) -> Unit,
    onRunRecipe: (String) -> Unit,
    onOpenRun: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = osViewModel<RecipesViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    RecipesContent(
        state = state,
        documentIds = documentIds,
        onAction = viewModel::onAction,
        onBack = onBack,
        onEditRecipe = onEditRecipe,
        onRunRecipe = onRunRecipe,
        onOpenRun = onOpenRun,
        modifier = modifier,
    )
}

/** The screen given its state. Stateless, so a screenshot can draw any state. */
@Composable
fun RecipesContent(
    state: RecipesUiState,
    documentIds: List<String>,
    onAction: (RecipesAction) -> Unit,
    onBack: () -> Unit,
    onEditRecipe: (String?) -> Unit,
    onRunRecipe: (String) -> Unit,
    onOpenRun: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val hostState = remember { SnackbarHostState() }
    val undo = rememberUndoHost(hostState)
    val undoLabel = stringResource(R.string.os_feature_recipes_impl_undo)
    val deletedText = stringResource(R.string.os_feature_recipes_impl_deleted)
    val messageText = state.message?.let { stringResource(messageRes(it)) }

    LaunchedEffect(state.undoToken) {
        if (state.undoToken != null) undo.showUndo(deletedText, undoLabel) { onAction(RecipesAction.UndoDelete) }
    }
    LaunchedEffect(state.message) {
        messageText?.let { undo.show(it) }
    }

    val pending by rememberUpdatedState(state.pendingExport)
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(JSON_MIME)) { uri ->
        val text = pending?.text
        val written = uri != null && text != null && writeRecipeText(context, uri, text)
        onAction(RecipesAction.ExportFinished(written))
    }
    LaunchedEffect(state.pendingExport?.token) {
        state.pendingExport?.let { exportLauncher.launch(it.fileName) }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { onAction(RecipesAction.Import(readRecipeText(context, it))) }
    }

    Box(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            RecipeHeader(
                title = stringResource(R.string.os_feature_recipes_impl_title),
                onBack = onBack,
                subtitle = if (documentIds.isEmpty()) {
                    null
                } else {
                    pluralDocuments(documentIds.size)
                },
            )
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            ) {
                if (documentIds.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.os_feature_recipes_impl_choose_hint),
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OsPrimaryButton(
                        text = stringResource(R.string.os_feature_recipes_impl_new),
                        onClick = { onEditRecipe(null) },
                        icon = OsIcons.Add,
                    )
                    OsSecondaryButton(
                        text = stringResource(R.string.os_feature_recipes_impl_import),
                        onClick = { importLauncher.launch(arrayOf(JSON_MIME)) },
                        icon = OsIcons.Download,
                    )
                }
                ProblemList(
                    problems = state.importProblems,
                    onDismiss = { onAction(RecipesAction.DismissProblems) },
                )

                OsSectionHeader(text = stringResource(R.string.os_feature_recipes_impl_saved))
                if (state.recipes.isEmpty()) {
                    OsEmptyState(
                        title = stringResource(R.string.os_feature_recipes_impl_empty_title),
                        message = stringResource(R.string.os_feature_recipes_impl_empty_message),
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                }
                state.recipes.forEach { recipe ->
                    OsListRow(
                        title = recipe.name,
                        subtitle = if (documentIds.isEmpty()) null else stringResource(R.string.os_feature_recipes_impl_run_hint),
                        leading = OsIcons.Sliders,
                        onClick = {
                            if (documentIds.isEmpty()) onEditRecipe(recipe.id) else onRunRecipe(recipe.id)
                        },
                        trailing = {
                            Row {
                                OsIconButton(
                                    icon = OsIcons.Edit,
                                    contentDescription = stringResource(R.string.os_feature_recipes_impl_cd_edit, recipe.name),
                                    onClick = { onEditRecipe(recipe.id) },
                                )
                                OsIconButton(
                                    icon = OsIcons.Share,
                                    contentDescription = stringResource(R.string.os_feature_recipes_impl_cd_export, recipe.name),
                                    onClick = { onAction(RecipesAction.Export(recipe.id)) },
                                )
                                OsIconButton(
                                    icon = OsIcons.Delete,
                                    contentDescription = stringResource(R.string.os_feature_recipes_impl_cd_delete, recipe.name),
                                    onClick = { onAction(RecipesAction.Delete(recipe.id)) },
                                )
                            }
                        },
                    )
                }

                OsSectionHeader(text = stringResource(R.string.os_feature_recipes_impl_runs))
                if (state.runs.isEmpty()) {
                    Text(
                        text = stringResource(R.string.os_feature_recipes_impl_no_runs),
                        color = OsTheme.colors.inkFaint,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                state.runs.forEach { run -> RunRow(run = run, onOpen = { onOpenRun(run.id) }) }
            }
        }
        OsSnackbarHost(
            hostState = hostState,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}

/** One recent run: its recipe's name, when it started, and whether it has finished. */
@Composable
private fun RunRow(run: RecipeRunRow, onOpen: () -> Unit) {
    val date = DateUtils.formatDateTime(
        LocalContext.current,
        run.createdAt,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL,
    )
    OsListRow(
        title = run.recipeName.ifBlank { stringResource(R.string.os_feature_recipes_impl_unknown_recipe) },
        subtitle = stringResource(
            if (run.finished) R.string.os_feature_recipes_impl_run_finished else R.string.os_feature_recipes_impl_run_working,
            date,
        ),
        leading = OsIcons.Pages,
        onClick = onOpen,
    )
}

private const val JSON_MIME: String = "application/json"

/** The line the snackbar shows for a result of the recipe list. */
private fun messageRes(message: RecipesMessage): Int = when (message) {
    RecipesMessage.IMPORTED -> R.string.os_feature_recipes_impl_msg_imported
    RecipesMessage.IMPORT_REJECTED -> R.string.os_feature_recipes_impl_msg_import_rejected
    RecipesMessage.IMPORT_UNREADABLE -> R.string.os_feature_recipes_impl_msg_import_unreadable
    RecipesMessage.RESTORED -> R.string.os_feature_recipes_impl_msg_restored
    RecipesMessage.DELETED -> R.string.os_feature_recipes_impl_msg_deleted
    RecipesMessage.EXPORTED -> R.string.os_feature_recipes_impl_msg_exported
    RecipesMessage.EXPORT_FAILED -> R.string.os_feature_recipes_impl_msg_export_failed
}

@Composable
private fun pluralDocuments(count: Int): String = pluralStringResource(R.plurals.os_feature_recipes_impl_documents_chosen, count, count)
